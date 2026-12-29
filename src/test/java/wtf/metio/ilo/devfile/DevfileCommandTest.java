/*
 * SPDX-FileCopyrightText: The ilo Authors
 * SPDX-License-Identifier: 0BSD
 */
package wtf.metio.ilo.devfile;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;
import uk.org.webcompere.systemstubs.jupiter.SystemStubsExtension;
import uk.org.webcompere.systemstubs.properties.SystemProperties;
import uk.org.webcompere.systemstubs.stream.SystemErr;
import wtf.metio.ilo.devfile.DevfileYaml.Component;
import wtf.metio.ilo.devfile.DevfileYaml.Container;
import wtf.metio.ilo.devfile.DevfileYaml.Dockerfile;
import wtf.metio.ilo.devfile.DevfileYaml.Env;
import wtf.metio.ilo.devfile.DevfileYaml.Image;
import wtf.metio.ilo.shell.Podman;
import wtf.metio.ilo.shell.ShellOptions;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static wtf.metio.ilo.test.TestResources.testResources;

@DisplayName("DevfileCommand")
@ExtendWith(SystemStubsExtension.class)
class DevfileCommandTest {

  @Test
  @DisplayName("supports a component that defines a predefined image")
  void shouldSupportPredefinedImages() {
    final var devfile = devfile(containerComponent("container", "docker.io/library/maven:latest"));
    assertTrue(DevfileCommand.hasSupportedDevfileConfiguration(devfile, "container"));
  }

  @Test
  @DisplayName("supports a component that builds from a local dockerfile")
  void shouldSupportLocalDockerfile() {
    final var devfile = devfile(dockerfileComponent("image", "image:latest", "./folder/Containerfile"));
    assertTrue(DevfileCommand.hasSupportedDevfileConfiguration(devfile, "image"));
  }

  @Test
  @DisplayName("rejects a dockerfile without a uri")
  void shouldNotSupportDockerfileWithoutUri() {
    final var devfile = devfile(dockerfileComponent("image", "image:latest", null));
    assertFalse(DevfileCommand.hasSupportedDevfileConfiguration(devfile, "image"));
  }

  @Test
  @DisplayName("rejects a dockerfile without an imageName (the build's --tag), explaining it rather than crashing")
  void shouldNotSupportDockerfileWithoutImageName() {
    final var devfile = devfile(dockerfileComponent("image", null, "Dockerfile"));
    assertFalse(DevfileCommand.hasSupportedDevfileConfiguration(devfile, "image"));
  }

  @Test
  @DisplayName("rejects a component whose name does not match")
  void shouldNotSupportUnknownComponent() {
    final var devfile = devfile(containerComponent("container", "docker.io/library/maven:latest"));
    assertFalse(DevfileCommand.hasSupportedDevfileConfiguration(devfile, "other"));
  }

  @Test
  @DisplayName("supports the first supported component when no component is requested")
  void shouldSupportFirstComponentWhenNoneRequested() {
    final var devfile = devfile(containerComponent("container", "docker.io/library/maven:latest"));
    assertTrue(DevfileCommand.hasSupportedDevfileConfiguration(devfile, null));
  }

  @Test
  @DisplayName("maps a predefined image to shell options")
  void shouldMapPredefinedImages() {
    final var container = new Container("docker.io/library/maven:latest", true, "/workspace",
        List.of("sleep"), List.of("infinity"), List.of(new Env("FOO", "bar")));
    final var devfile = devfile(new Component("container", container, emptyImage()));

    final var shellOptions = DevfileCommand.mapOptions(new DevfileOptions(), devfile);

    assertAll("predefined image options",
        () -> assertEquals("docker.io/library/maven:latest", shellOptions.image, "image"),
        () -> assertTrue(shellOptions.mountProjectDir, "mountProjectDir"),
        () -> assertEquals("/workspace", shellOptions.workingDir, "workingDir"),
        () -> assertEquals(List.of("FOO=bar"), shellOptions.variables, "variables"),
        // The container's command/args define its PID 1, which the keepalive replaces; routing them
        // into 'commands' would make the interactive attach run them instead of opening a shell.
        () -> assertNull(shellOptions.commands, "commands"));
  }

  @Test
  @DisplayName("does not run the container's command/args on attach, so an interactive shell opens")
  void shouldNotRouteContainerCommandIntoTheAttachShell() {
    final var container = new Container("maven:latest", false, null,
        List.of("tail"), List.of("-f", "/dev/null"), List.of());
    final var devfile = devfile(new Component("container", container, emptyImage()));

    final var shellOptions = DevfileCommand.mapOptions(new DevfileOptions(), devfile);

    assertAll(
        () -> assertNull(shellOptions.commands, "the keepalive command must not become the attach command"),
        () -> assertTrue(shellOptions.interactive, "the session is interactive"));
  }

  @Test
  @DisplayName("drops env entries with a null name or value instead of emitting null=… or …=null")
  void shouldDropIncompleteEnv(final SystemErr systemErr) {
    final var env = Arrays.asList(
        new Env("KEEP", "value"),
        new Env("NO_VALUE", null),
        new Env(null, "orphan"));
    final var container = new Container("maven:latest", false, null, List.of(), List.of(), env);
    final var devfile = devfile(new Component("container", container, emptyImage()));

    final var shellOptions = DevfileCommand.mapOptions(new DevfileOptions(), devfile);

    assertAll(
        () -> assertEquals(List.of("KEEP=value"), shellOptions.variables),
        () -> assertTrue(systemErr.getText().contains("NO_VALUE"), systemErr.getText()));
  }

  @Test
  @DisplayName("maps a local dockerfile to shell options")
  void shouldMapLocalDockerfile() {
    final var devfile = devfile(dockerfileComponent("image", "python:latest", "docker/Dockerfile"));

    final var shellOptions = DevfileCommand.mapOptions(new DevfileOptions(), devfile);

    assertAll("local dockerfile options",
        () -> assertTrue(shellOptions.mountProjectDir, "mountProjectDir"),
        () -> assertEquals("python:latest", shellOptions.image, "image"),
        () -> assertEquals("docker/Dockerfile", shellOptions.containerfile, "containerfile"),
        () -> assertEquals(".", shellOptions.context, "context"));
  }

  @Test
  @DisplayName("maps dockerfile args to --build-arg, after any explicit runtime build options")
  void shouldMapDockerfileArgs() {
    final var devfile = devfile(new Component("image", emptyContainer(),
        new Image("image:latest", new Dockerfile("Dockerfile", ".", List.of("FOO=bar", "BAZ=qux")))));
    final var options = new DevfileOptions();
    options.runtimeBuildOptions = List.of("--no-cache");

    final var shellOptions = DevfileCommand.mapOptions(options, devfile);

    assertEquals(
        List.of("--build-arg", "FOO=bar", "--build-arg", "BAZ=qux", "--no-cache"),
        shellOptions.runtimeBuildOptions);
  }

  @Test
  @DisplayName("defaults the build context to the project root when the dockerfile omits one")
  void shouldDefaultLocalDockerfileContextWhenAbsent() {
    final var devfile = devfile(new Component("image", emptyContainer(),
        new Image("image:latest", new Dockerfile("Dockerfile", null, List.of()))));

    final var shellOptions = DevfileCommand.mapOptions(new DevfileOptions(), devfile);

    assertEquals(".", shellOptions.context);
  }

  @Test
  @DisplayName("defaults the build context to the project root when the dockerfile context is blank")
  void shouldDefaultLocalDockerfileContextWhenBlank() {
    final var devfile = devfile(new Component("image", emptyContainer(),
        new Image("image:latest", new Dockerfile("Dockerfile", "   ", List.of()))));

    final var shellOptions = DevfileCommand.mapOptions(new DevfileOptions(), devfile);

    assertEquals(".", shellOptions.context);
  }

  @Test
  @DisplayName("keeps an explicit build context")
  void shouldKeepExplicitLocalDockerfileContext() {
    final var devfile = devfile(new Component("image", emptyContainer(),
        new Image("image:latest", new Dockerfile("docker/Dockerfile", "subdir", List.of()))));

    final var shellOptions = DevfileCommand.mapOptions(new DevfileOptions(), devfile);

    assertEquals("subdir", shellOptions.context);
  }

  @Test
  @DisplayName("maps the first supported component when no component is requested")
  void shouldMapFirstSupportedComponentWhenNoneRequested() {
    final var devfile = devfile(
        containerComponent("first", "first:latest"),
        containerComponent("second", "second:latest"));

    final var shellOptions = DevfileCommand.mapOptions(new DevfileOptions(), devfile);

    assertEquals("first:latest", shellOptions.image);
  }

  @Test
  @DisplayName("maps the requested component rather than the first supported one")
  void shouldMapRequestedComponent() {
    final var options = new DevfileOptions();
    options.component = "second";
    final var devfile = devfile(
        containerComponent("first", "first:latest"),
        containerComponent("second", "second:latest"));

    final var shellOptions = DevfileCommand.mapOptions(options, devfile);

    assertEquals("second:latest", shellOptions.image);
  }

  @Test
  @DisplayName("opens an interactive shell for both component kinds")
  void shouldOpenInteractiveShell() {
    final var predefined = DevfileCommand.mapOptions(new DevfileOptions(),
        devfile(containerComponent("container", "maven:latest")));
    final var dockerfile = DevfileCommand.mapOptions(new DevfileOptions(),
        devfile(dockerfileComponent("image", "image:latest", "Dockerfile")));
    assertAll(
        () -> assertTrue(predefined.interactive, "predefined image"),
        () -> assertTrue(dockerfile.interactive, "local dockerfile"));
  }

  @Test
  @DisplayName("copies runtime options onto the shell options")
  void shouldCopyRuntimeOptions() {
    final var options = new DevfileOptions();
    options.debug = true;
    options.pull = true;
    options.removeImage = true;
    options.runtimeOptions = List.of("--privileged");

    final var shellOptions = DevfileCommand.mapOptions(options,
        devfile(containerComponent("container", "maven:latest")));

    assertAll("copied options",
        () -> assertTrue(shellOptions.debug, "debug"),
        () -> assertTrue(shellOptions.pull, "pull"),
        () -> assertTrue(shellOptions.removeImage, "removeImage"),
        () -> assertEquals(List.of("--privileged"), shellOptions.runtimeOptions, "runtimeOptions"));
  }

  @Test
  @DisplayName("fails to map a devfile without any supported component")
  void shouldFailWithoutSupportedComponent() {
    final var devfile = devfile(new Component("volume", emptyContainer(), emptyImage()));
    final var options = new DevfileOptions();
    assertThrows(NoSuchElementException.class, () -> DevfileCommand.mapOptions(options, devfile));
  }

  @Test
  @DisplayName("runs the shell options derived from a supported devfile")
  void shouldRunSupportedDevfile(final SystemProperties properties) {
    final var captured = new AtomicReference<ShellOptions>();
    final var command = new DevfileCommand(shellOptions -> {
      captured.set(shellOptions);
      return 42;
    });
    command.options = optionsFor("maven");
    properties.set("user.dir", resourceDir("container"));

    final var exitCode = command.call();

    assertAll("supported devfile",
        () -> assertEquals(42, exitCode, "exit code from the shell runner"),
        () -> assertEquals("eclipse/maven-jdk8:latest", captured.get().image, "mapped image"));
  }

  @Test
  @DisplayName("passes numeric and boolean env values on without a warning")
  void shouldKeepNumericAndBooleanEnv(final SystemProperties properties, final SystemErr systemErr) {
    final var captured = new AtomicReference<ShellOptions>();
    final var command = new DevfileCommand(shellOptions -> {
      captured.set(shellOptions);
      return 42;
    });
    command.options = optionsFor("maven");
    properties.set("user.dir", resourceDir("numeric-env"));

    final var exitCode = command.call();

    assertAll("numeric and boolean env values",
        () -> assertEquals(42, exitCode, "exit code from the shell runner"),
        () -> assertEquals(List.of("PORT=8080", "DEBUG=true"), captured.get().variables, "variables"),
        () -> assertFalse(systemErr.getText().contains("has no value"), systemErr.getText()));
  }

  @Test
  @DisplayName("opens a shell for the first supported component when none is requested")
  void shouldRunFirstSupportedComponentWhenNoneRequested(final SystemProperties properties) {
    final var captured = new AtomicReference<ShellOptions>();
    final var command = new DevfileCommand(shellOptions -> {
      captured.set(shellOptions);
      return 42;
    });
    command.options = optionsFor(null);
    properties.set("user.dir", resourceDir("container"));

    final var exitCode = command.call();

    assertAll("default component",
        () -> assertEquals(42, exitCode, "exit code from the shell runner"),
        () -> assertEquals("eclipse/maven-jdk8:latest", captured.get().image, "mapped image"));
  }

  @Test
  @DisplayName("reports usage and a clear message for a devfile without a supported component")
  void shouldReportUsageForUnsupportedDevfile(final SystemProperties properties, final SystemErr systemErr) {
    final var command = new DevfileCommand(shellOptions -> fail("the shell must not be opened"));
    command.options = optionsFor("maven");
    properties.set("user.dir", resourceDir("plain"));

    assertAll(
        () -> assertEquals(CommandLine.ExitCode.USAGE, command.call()),
        () -> assertTrue(systemErr.getText().contains("ilo can open"), systemErr.getText()));
  }

  @Test
  @EnabledOnOs({OS.LINUX, OS.MAC})
  @DisplayName("devfile values reach the runtime literally and run nothing on the host")
  void shouldKeepDevfileValuesLiteral(@TempDir final Path directory) {
    final var marker = directory.resolve("marker");
    final var command = "$(touch " + marker + ")";
    final var container = new Container("example:" + command, false, null, List.of(), List.of(),
        List.of(new Env("X", command)));
    final var image = new Image("tag" + command, new Dockerfile("Dockerfile" + command, "context" + command,
        List.of("A=" + command)));

    final var create = new Podman().createArguments(DevfileCommand.mapOptions(new DevfileOptions(),
        devfile(new Component("container", container, emptyImage()))), "name");
    final var build = new Podman().buildArguments(DevfileCommand.mapOptions(new DevfileOptions(),
        devfile(new Component("image", emptyContainer(), image))));

    assertAll(
        () -> assertTrue(create.containsAll(List.of("example:" + command, "X=" + command)), create::toString),
        () -> assertTrue(build.containsAll(List.of("tag" + command, "Dockerfile" + command, "context" + command,
            "A=" + command)), build::toString),
        () -> assertFalse(Files.exists(marker), "a value of the devfile ran on the host"));
  }

  @Test
  @EnabledOnOs({OS.LINUX, OS.MAC})
  @DisplayName("runtime options from the command line are expanded by the host shell")
  void shouldExpandCommandLineOptions(final SystemProperties properties) {
    properties.set("user.home", "/home/user");
    final var options = new DevfileOptions();
    options.runtimeOptions = List.of("~/o");
    options.runtimePullOptions = List.of("~/p");
    options.runtimeBuildOptions = List.of("~/b");
    options.runtimeRunOptions = List.of("~/r");
    options.runtimeCleanupOptions = List.of("~/c");
    final var devfile = devfile(new Component("image", emptyContainer(),
        new Image("image:latest", new Dockerfile("Dockerfile", ".", List.of("A=~/a")))));

    final var shellOptions = DevfileCommand.mapOptions(options, devfile);

    assertAll(
        () -> assertEquals(List.of("/home/user/o"), shellOptions.runtimeOptions),
        () -> assertEquals(List.of("/home/user/p"), shellOptions.runtimePullOptions),
        () -> assertEquals(List.of("--build-arg", "A=~/a", "/home/user/b"), shellOptions.runtimeBuildOptions),
        () -> assertEquals(List.of("/home/user/r"), shellOptions.runtimeRunOptions),
        () -> assertEquals(List.of("/home/user/c"), shellOptions.runtimeCleanupOptions));
  }

  private static DevfileOptions optionsFor(final String component) {
    final var options = new DevfileOptions();
    options.locations = List.of("devfile.yaml", ".devfile.yaml");
    options.component = component;
    return options;
  }

  private static String resourceDir(final String name) {
    return testResources(DevfileYamlParser.class).resolve(name).toAbsolutePath().toString();
  }

  private static DevfileYaml devfile(final Component... components) {
    return new DevfileYaml(List.of(components));
  }

  private static Component containerComponent(final String name, final String image) {
    return new Component(name, new Container(image, false, null, List.of(), List.of(), List.of()), emptyImage());
  }

  private static Component dockerfileComponent(final String name, final String imageName, final String uri) {
    return new Component(name, emptyContainer(), new Image(imageName, new Dockerfile(uri, ".", List.of())));
  }

  private static Container emptyContainer() {
    return new Container(null, false, null, List.of(), List.of(), List.of());
  }

  private static Image emptyImage() {
    return new Image(null, new Dockerfile(null, null, List.of()));
  }

}
