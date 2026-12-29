/*
 * SPDX-FileCopyrightText: The ilo Authors
 * SPDX-License-Identifier: 0BSD
 */
package wtf.metio.ilo.devcontainer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import uk.org.webcompere.systemstubs.jupiter.SystemStubsExtension;
import uk.org.webcompere.systemstubs.properties.SystemProperties;
import uk.org.webcompere.systemstubs.stream.SystemErr;
import wtf.metio.devcontainer.BuildBuilder;
import wtf.metio.devcontainer.Devcontainer;
import wtf.metio.devcontainer.DevcontainerBuilder;
import wtf.metio.devcontainer.Mount;
import wtf.metio.devcontainer.MountObject;
import wtf.metio.devcontainer.MountType;
import wtf.metio.devcontainer.ShutdownAction;
import wtf.metio.devcontainer.UserEnvProbe;
import wtf.metio.ilo.compose.ComposeOptions;
import wtf.metio.ilo.compose.ComposeRuntime;
import wtf.metio.ilo.shell.Podman;
import wtf.metio.ilo.shell.ShellOptions;
import wtf.metio.ilo.shell.ShellVolumeBehavior;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("DevcontainerOptionsMapper")
@ExtendWith(SystemStubsExtension.class)
class DevcontainerOptionsMapperTest {

  // The fixed devcontainer.json location every shell-options test maps against, so build.dockerfile /
  // build.context resolution has a deterministic, absolute base directory regardless of the test's CWD.
  private static final Path DEVCONTAINER_JSON = Paths.get("/project/.devcontainer/devcontainer.json");

  private static final Path WORKSPACE = Paths.get("/project").toAbsolutePath();

  private static final DevcontainerVariables VARIABLES = new DevcontainerVariables(Map.of("TAG", "1.2"), WORKSPACE);

  private static ShellOptions shellOptions(final DevcontainerOptions options, final Devcontainer devcontainer) {
    return DevcontainerOptionsMapper.shellOptions(options, devcontainer, DEVCONTAINER_JSON, VARIABLES);
  }

  private static ComposeOptions composeOptions(final DevcontainerOptions options, final Devcontainer devcontainer, final Path json) {
    return DevcontainerOptionsMapper.composeOptions(options, devcontainer, json, VARIABLES);
  }

  @Nested
  @DisplayName("shell options")
  class ShellOptionsMapper {

    @Test
    @DisplayName("returns non-null values")
    void shouldReturnNonNullValues() {
      assertNotNull(shellOptions(new DevcontainerOptions(), DevcontainerBuilder.builder().create()));
    }

    @Test
    @DisplayName("maps the image field")
    void shouldMapImage() {
      // given
      final var options = new DevcontainerOptions();
      final var json = DevcontainerBuilder.builder().image("example:123").create();

      // when
      final var shellOptions = shellOptions(options, json);

      // then
      assertEquals(json.image(), shellOptions.image);
    }

    // The directory build paths are resolved against — the parent of the fixed devcontainer.json.
    private static final Path BASE = DEVCONTAINER_JSON.toAbsolutePath().getParent();

    @Test
    @DisplayName("resolves the dockerFile field against the devcontainer.json directory")
    void shouldMapDockerfile() {
      // given
      final var options = new DevcontainerOptions();
      final var json = DevcontainerBuilder.builder().build(BuildBuilder.builder().dockerfile("some.dockerfile").create()).create();

      // when
      final var shellOptions = shellOptions(options, json);

      // then — not the verbatim "some.dockerfile", but resolved against the json's directory
      assertEquals(BASE.resolve("some.dockerfile").toString(), shellOptions.containerfile);
    }

    @Test
    @DisplayName("resolves the context field against the devcontainer.json directory")
    void shouldMapContext() {
      // given
      final var options = new DevcontainerOptions();
      final var json = DevcontainerBuilder.builder().build(BuildBuilder.builder().context("example").create()).create();

      // when
      final var shellOptions = shellOptions(options, json);

      // then
      assertEquals(BASE.resolve("example").toString(), shellOptions.context);
    }

    @Test
    @DisplayName("resolves a Dockerfile in a .devcontainer subfolder, not the project root")
    void shouldResolveDockerfileInSubfolder() {
      // The idiomatic layout: .devcontainer/devcontainer.json + .devcontainer/Dockerfile, context ".".
      final var json = DevcontainerBuilder.builder()
          .build(BuildBuilder.builder().dockerfile("Dockerfile").context(".").create())
          .create();

      final var shellOptions = shellOptions(new DevcontainerOptions(), json);

      assertAll(
          () -> assertEquals(BASE.resolve("Dockerfile").toString(), shellOptions.containerfile,
              "the Dockerfile resolves next to the devcontainer.json, not in the working directory"),
          () -> assertEquals(BASE.toString(), shellOptions.context, "context '.' resolves to the json's directory"));
    }

    @Test
    @DisplayName("maps the forwardPorts field")
    void shouldMapForwardPorts() {
      // given
      final var options = new DevcontainerOptions();
      final var json = DevcontainerBuilder.builder().forwardPorts(List.of("123", "456")).create();

      // when
      final var shellOptions = shellOptions(options, json);

      // then
      assertIterableEquals(List.of("123:123", "456:456"), shellOptions.ports);
    }

    @Test
    @DisplayName("keeps a numeric hostPort:containerPort forwardPorts entry verbatim")
    void shouldKeepNumericHostPort() {
      final var json = DevcontainerBuilder.builder().forwardPorts(List.of("8080:5432", "8080")).create();
      assertIterableEquals(List.of("8080:5432", "8080:8080"), shellOptions(new DevcontainerOptions(), json).ports);
    }

    @Test
    @DisplayName("drops a Compose-only service:port forwardPorts entry with a warning on the single-container path")
    void shouldDropServicePort(final SystemErr systemErr) {
      final var json = DevcontainerBuilder.builder().forwardPorts(List.of("db:5432", "8080")).create();
      assertIterableEquals(List.of("8080:8080"), shellOptions(new DevcontainerOptions(), json).ports);
      assertTrue(systemErr.getText().contains("db:5432"), systemErr.getText());
    }

    @Test
    @DisplayName("maps the runArgs field")
    void shouldMapRunArgs() {
      // given
      final var options = new DevcontainerOptions();
      final var json = DevcontainerBuilder.builder().runArgs(List.of("--cap-add=SYS_PTRACE", "--security-opt")).create();

      // when
      final var shellOptions = shellOptions(options, json);

      // then
      assertIterableEquals(List.of("--cap-add=SYS_PTRACE", "--security-opt"), shellOptions.runtimeRunOptions);
    }

    @Test
    @DisplayName("--interactive is set to true")
    void shouldEnableInteractiveMode() {
      // given
      final var options = new DevcontainerOptions();
      final var json = DevcontainerBuilder.builder().create();

      // when
      final var shellOptions = shellOptions(options, json);

      // then
      assertTrue(shellOptions.interactive);
    }

    @Test
    @DisplayName("--missing-volumes is set to CREATE")
    void shouldCreateMissingVolumes() {
      // given
      final var options = new DevcontainerOptions();
      final var json = DevcontainerBuilder.builder().create();

      // when
      final var shellOptions = shellOptions(options, json);

      // then
      assertEquals(ShellVolumeBehavior.CREATE, shellOptions.missingVolumes);
    }

    @Test
    @DisplayName("defaults the context to the devcontainer.json directory when none is specified")
    void shouldUseDefaultForMissingContext() {
      // given
      final var options = new DevcontainerOptions();
      final var json = DevcontainerBuilder.builder().create();

      // when
      final var shellOptions = shellOptions(options, json);

      // then — the '.' default resolves to the json's directory
      assertEquals(BASE.toString(), shellOptions.context);
    }

    @Test
    @DisplayName("sets the default dockerfile in case none is specified")
    void shouldUseDefaultForMissingDockerfile() {
      // given
      final var options = new DevcontainerOptions();
      final var json = DevcontainerBuilder.builder().create();

      // when
      final var shellOptions = shellOptions(options, json);

      // then
      assertEquals("", shellOptions.containerfile);
    }

    @Test
    @DisplayName("maps the shell option")
    void shouldMapShell() {
      final var options = new DevcontainerOptions();
      options.shell = "/bin/zsh";
      assertEquals("/bin/zsh", shellOptions(options, DevcontainerBuilder.builder().create()).shell);
    }

    @Test
    @DisplayName("maps the fresh flag")
    void shouldMapFresh() {
      final var options = new DevcontainerOptions();
      options.fresh = true;
      assertTrue(shellOptions(options, DevcontainerBuilder.builder().create()).fresh);
    }

    @Test
    @DisplayName("overrides the command by default when the definition is silent")
    void shouldOverrideCommandByDefault() {
      assertTrue(shellOptions(new DevcontainerOptions(), DevcontainerBuilder.builder().create()).overrideCommand);
    }

    @Test
    @DisplayName("honours overrideCommand=false from the devcontainer definition")
    void shouldRespectOverrideCommandFalse() {
      final var json = DevcontainerBuilder.builder().overrideCommand(false).create();
      assertFalse(shellOptions(new DevcontainerOptions(), json).overrideCommand);
    }

    @Test
    @DisplayName("maps workspaceFolder to the working directory")
    void shouldMapWorkspaceFolder() {
      final var json = DevcontainerBuilder.builder().workspaceFolder("/workspaces/project").create();
      assertEquals("/workspaces/project", shellOptions(new DevcontainerOptions(), json).workingDir);
    }

    @Test
    @DisplayName("maps containerEnv to --env values")
    void shouldMapContainerEnv() {
      final var json = DevcontainerBuilder.builder().containerEnv(Map.of("KEY", "value")).create();
      assertIterableEquals(List.of("KEY=value"), shellOptions(new DevcontainerOptions(), json).variables);
    }

    @Test
    @DisplayName("drops containerEnv entries with a null value and warns about them")
    void shouldDropNullContainerEnv(final SystemErr systemErr) {
      final var env = new HashMap<String, String>();
      env.put("KEEP", "value");
      env.put("DROP", null);
      final var json = DevcontainerBuilder.builder().containerEnv(env).create();
      assertIterableEquals(List.of("KEEP=value"), shellOptions(new DevcontainerOptions(), json).variables);
      assertTrue(systemErr.getText().contains("DROP"), systemErr.getText());
    }

    @Test
    @DisplayName("maps remoteEnv to remote (exec) variables, dropping null values")
    void shouldMapRemoteEnv() {
      final var env = new HashMap<String, String>();
      env.put("KEEP", "value");
      env.put("DROP", null);
      final var json = DevcontainerBuilder.builder().remoteEnv(env).create();
      assertIterableEquals(List.of("KEEP=value"), shellOptions(new DevcontainerOptions(), json).remoteVariables);
    }

    @Test
    @DisplayName("maps userEnvProbe to interactive shell arguments")
    void shouldMapUserEnvProbe() {
      assertAll(
          () -> assertEquals(List.of("-l", "-i"), shellArgumentsFor(UserEnvProbe.loginInteractiveShell)),
          () -> assertEquals(List.of("-l"), shellArgumentsFor(UserEnvProbe.loginShell)),
          () -> assertEquals(List.of("-i"), shellArgumentsFor(UserEnvProbe.interactiveShell)),
          () -> assertEquals(List.of(), shellArgumentsFor(UserEnvProbe.none)));
    }

    @Test
    @DisplayName("adds no shell arguments when userEnvProbe is unset")
    void shouldNotMapAbsentUserEnvProbe() {
      assertEquals(List.of(),
          shellOptions(new DevcontainerOptions(), DevcontainerBuilder.builder().create()).shellArguments);
    }

    private List<String> shellArgumentsFor(final UserEnvProbe probe) {
      final var json = DevcontainerBuilder.builder().userEnvProbe(probe).create();
      return shellOptions(new DevcontainerOptions(), json).shellArguments;
    }

    @Test
    @DisplayName("maps the workspaceMount override")
    void shouldMapWorkspaceMount() {
      final var json = DevcontainerBuilder.builder().workspaceMount("type=bind,source=/h,target=/w").create();
      assertEquals("type=bind,source=/h,target=/w", shellOptions(new DevcontainerOptions(), json).workspaceMount);
    }

    @Test
    @DisplayName("keeps the container running on exit for shutdownAction none")
    void shouldKeepRunningForShutdownActionNone() {
      final var json = DevcontainerBuilder.builder().shutdownAction(ShutdownAction.none).create();
      assertTrue(shellOptions(new DevcontainerOptions(), json).keepRunningOnExit);
    }

    @Test
    @DisplayName("stops the container on exit when shutdownAction is unset")
    void shouldNotKeepRunningByDefault() {
      assertFalse(shellOptions(new DevcontainerOptions(), DevcontainerBuilder.builder().create()).keepRunningOnExit);
    }

    @Test
    @DisplayName("maps an object-form mount to --mount honoring its declared type")
    void shouldMapObjectMount() {
      final var json = DevcontainerBuilder.builder()
          .mounts(List.of(new Mount(null, new MountObject(MountType.bind, "/host/cache", "/cache"))))
          .create();
      assertIterableEquals(List.of("--mount", "type=bind,source=/host/cache,target=/cache"),
          shellOptions(new DevcontainerOptions(), json).runtimeRunOptions);
    }

    @Test
    @DisplayName("keeps a source-less anonymous volume mount")
    void shouldMapAnonymousVolumeMount() {
      final var json = DevcontainerBuilder.builder()
          .mounts(List.of(new Mount(null, new MountObject(MountType.volume, null, "/cache"))))
          .create();
      assertIterableEquals(List.of("--mount", "type=volume,target=/cache"),
          shellOptions(new DevcontainerOptions(), json).runtimeRunOptions);
    }

    @Test
    @DisplayName("forwards a string-form mount verbatim")
    void shouldForwardStringMount() {
      final var json = DevcontainerBuilder.builder()
          .mounts(List.of(new Mount("source=dind,target=/var/lib/docker,type=volume", null)))
          .create();
      assertIterableEquals(List.of("--mount", "source=dind,target=/var/lib/docker,type=volume"),
          shellOptions(new DevcontainerOptions(), json).runtimeRunOptions);
    }

    @Test
    @DisplayName("ignores a mount that carries neither a string nor a populated object, and warns")
    void shouldIgnoreEmptyMount(final SystemErr systemErr) {
      final var json = DevcontainerBuilder.builder()
          .mounts(List.of(new Mount(null, null), new Mount(null, new MountObject(null, null, null))))
          .create();
      assertIterableEquals(List.of(), shellOptions(new DevcontainerOptions(), json).runtimeRunOptions);
      assertTrue(systemErr.getText().contains("mount"), systemErr.getText());
    }

    @Test
    @DisplayName("maps appPort alongside forwardPorts")
    void shouldMapAppPort() {
      final var json = DevcontainerBuilder.builder()
          .forwardPorts(List.of("8080"))
          .appPort(List.of("9090:90"))
          .create();
      assertIterableEquals(List.of("8080:8080", "9090:90"), shellOptions(new DevcontainerOptions(), json).ports);
    }

    @Test
    @DisplayName("maps containerUser to the remote user")
    void shouldMapContainerUser() {
      final var json = DevcontainerBuilder.builder().containerUser("node").create();
      assertEquals("node", shellOptions(new DevcontainerOptions(), json).remoteUser);
    }

    @Test
    @DisplayName("falls back to remoteUser when containerUser is absent")
    void shouldFallBackToRemoteUser() {
      final var json = DevcontainerBuilder.builder().remoteUser("vscode").create();
      assertEquals("vscode", shellOptions(new DevcontainerOptions(), json).remoteUser);
    }

    @Test
    @DisplayName("prefers containerUser over remoteUser")
    void shouldPreferContainerUser() {
      final var json = DevcontainerBuilder.builder().containerUser("node").remoteUser("vscode").create();
      assertEquals("node", shellOptions(new DevcontainerOptions(), json).remoteUser);
    }

    @Test
    @DisplayName("does not add the user to the run options")
    void shouldNotAddUserToRunOptions() {
      final var json = DevcontainerBuilder.builder().containerUser("node").create();
      assertIterableEquals(List.of(), shellOptions(new DevcontainerOptions(), json).runtimeRunOptions);
    }

    @Test
    @DisplayName("aligns the remote user UID by default")
    void shouldUpdateRemoteUserUidByDefault() {
      final var json = DevcontainerBuilder.builder().remoteUser("vscode").create();
      assertTrue(shellOptions(new DevcontainerOptions(), json).updateRemoteUserUID);
    }

    @Test
    @DisplayName("honors an explicit updateRemoteUserUID of false")
    void shouldHonorDisabledUpdateRemoteUserUid() {
      final var json = DevcontainerBuilder.builder().remoteUser("vscode").updateRemoteUserUID(false).create();
      assertFalse(shellOptions(new DevcontainerOptions(), json).updateRemoteUserUID);
    }

    @Test
    @DisplayName("maps init, privileged, capAdd and securityOpt to run options")
    void shouldMapSecurityAndInitFlags() {
      final var json = DevcontainerBuilder.builder()
          .init(true)
          .privileged(true)
          .capAdd(List.of("SYS_PTRACE"))
          .securityOpt(List.of("seccomp=unconfined"))
          .create();
      assertIterableEquals(
          List.of("--init", "--privileged", "--cap-add", "SYS_PTRACE", "--security-opt", "seccomp=unconfined"),
          shellOptions(new DevcontainerOptions(), json).runtimeRunOptions);
    }

    @Test
    @DisplayName("does not add init or privileged when false")
    void shouldNotAddInitOrPrivilegedWhenFalse() {
      final var json = DevcontainerBuilder.builder().init(false).privileged(false).create();
      assertIterableEquals(List.of(), shellOptions(new DevcontainerOptions(), json).runtimeRunOptions);
    }

    @Test
    @DisplayName("keeps runArgs ahead of the derived run options")
    void shouldKeepRunArgsFirst() {
      final var json = DevcontainerBuilder.builder().runArgs(List.of("--add-host=db:127.0.0.1")).init(true).create();
      assertIterableEquals(
          List.of("--add-host=db:127.0.0.1", "--init"),
          shellOptions(new DevcontainerOptions(), json).runtimeRunOptions);
    }

    @Test
    @DisplayName("maps build args, target and cacheFrom to build options")
    void shouldMapBuildOptions() {
      final var build = BuildBuilder.builder()
          .args(Map.of("VERSION", "1.2.3"))
          .target("builder")
          .cacheFrom(List.of("registry/image:cache"))
          .create();
      final var json = DevcontainerBuilder.builder().build(build).create();
      assertIterableEquals(
          List.of("--build-arg", "VERSION=1.2.3", "--target", "builder", "--cache-from", "registry/image:cache"),
          shellOptions(new DevcontainerOptions(), json).runtimeBuildOptions);
    }

    @Test
    @DisplayName("appends build.options verbatim to the build options")
    void shouldAppendBuildOptions() {
      final var build = BuildBuilder.builder()
          .options(List.of("--add-host=host.docker.internal:host-gateway"))
          .create();
      final var json = DevcontainerBuilder.builder().build(build).create();
      assertIterableEquals(
          List.of("--add-host=host.docker.internal:host-gateway"),
          shellOptions(new DevcontainerOptions(), json).runtimeBuildOptions);
    }

  }

  @Nested
  @DisplayName("compose options")
  class ComposeOptionsMapper {

    @Test
    @DisplayName("returns non-null values")
    void shouldReturnNonNullValues() {
      assertNotNull(composeOptions(new DevcontainerOptions(), DevcontainerBuilder.builder().create(), Paths.get(".")));
    }

    @Test
    @DisplayName("resolves the dockerComposeFile against the devcontainer.json directory")
    void shouldMapDockerComposeFile() {
      // given
      final var options = new DevcontainerOptions();
      final var json = DevcontainerBuilder.builder().dockerComposeFile(List.of("your-compose.yml")).create();
      // The compose file must be resolved relative to the devcontainer.json's directory rather than
      // relativized against the file itself; the expected path is built the same way so the assertion
      // holds on any OS (drive letters and separators differ on Windows).
      final var devcontainerJson = Paths.get("project", ".devcontainer", "devcontainer.json");
      final var expected = devcontainerJson.toAbsolutePath().getParent().resolve("your-compose.yml").toString();

      // when
      final var composeOptions = composeOptions(options, json, devcontainerJson);

      // then
      assertEquals(expected, composeOptions.file.get(0));
    }

    @Test
    @DisplayName("maps the service field")
    void shouldMapService() {
      // given
      final var options = new DevcontainerOptions();
      final var json = DevcontainerBuilder.builder().service("some-service").create();

      // when
      final var composeOptions = composeOptions(options, json, Paths.get("."));

      // then
      assertEquals(json.service(), composeOptions.service);
    }

    @Test
    @DisplayName("propagates --shell to the compose session")
    void shouldMapShell() {
      final var options = new DevcontainerOptions();
      options.shell = "/bin/zsh";
      assertEquals("/bin/zsh",
          composeOptions(options, DevcontainerBuilder.builder().create(), Paths.get(".")).shell);
    }

    @Test
    @DisplayName("propagates --fresh to the compose session")
    void shouldMapFresh() {
      final var options = new DevcontainerOptions();
      options.fresh = true;
      assertTrue(composeOptions(options, DevcontainerBuilder.builder().create(), Paths.get(".")).fresh);
    }

    @Test
    @DisplayName("--interactive is set to true")
    void shouldEnableInteractiveMode() {
      // given
      final var options = new DevcontainerOptions();
      final var json = DevcontainerBuilder.builder().create();

      // when
      final var composeOptions = composeOptions(options, json, Paths.get("."));

      // then
      assertTrue(composeOptions.interactive);
    }

    @Test
    @DisplayName("overrides the command by default when the definition is silent")
    void shouldOverrideCommandByDefault() {
      assertTrue(composeOptions(new DevcontainerOptions(), DevcontainerBuilder.builder().create(), Paths.get(".")).overrideCommand);
    }

    @Test
    @DisplayName("honours overrideCommand=false from the devcontainer definition")
    void shouldRespectOverrideCommandFalse() {
      final var json = DevcontainerBuilder.builder().overrideCommand(false).create();
      assertFalse(composeOptions(new DevcontainerOptions(), json, Paths.get(".")).overrideCommand);
    }

    @Test
    @DisplayName("keeps the services running on exit for shutdownAction none")
    void shouldKeepServicesRunningForShutdownActionNone() {
      final var json = DevcontainerBuilder.builder().shutdownAction(ShutdownAction.none).create();
      assertTrue(composeOptions(new DevcontainerOptions(), json, Paths.get(".")).keepRunningOnExit);
    }

    @Test
    @DisplayName("maps runServices to additional services to bring up")
    void shouldMapRunServices() {
      final var json = DevcontainerBuilder.builder().runServices(List.of("db", "cache")).create();
      assertIterableEquals(List.of("db", "cache"),
          composeOptions(new DevcontainerOptions(), json, Paths.get(".")).runServices);
    }

  }

  @Nested
  @DisplayName("host shell")
  @EnabledOnOs({OS.LINUX, OS.MAC})
  class HostShell {

    @TempDir
    private Path directory;

    @Test
    @DisplayName("containerEnv reaches the container literally and runs nothing on the host")
    void shouldKeepContainerEnvLiteral() {
      final var json = DevcontainerBuilder.builder().image("example:1").containerEnv(Map.of("X", command())).create();

      final var arguments = new Podman().createArguments(shellOptions(new DevcontainerOptions(), json), "name");

      assertLiteral(arguments, "X=" + command());
    }

    @Test
    @DisplayName("remoteEnv reaches the shell and the lifecycle commands literally")
    void shouldKeepRemoteEnvLiteral() {
      final var json = DevcontainerBuilder.builder().image("example:1").remoteEnv(Map.of("X", command())).create();
      final var options = shellOptions(new DevcontainerOptions(), json);

      assertLiteral(new Podman().attachArguments(options, "name"), "X=" + command());
      assertLiteral(new Podman().execArguments(options, "name", List.of("true")), "X=" + command());
    }

    @Test
    @DisplayName("runArgs, mounts and workspaceMount reach the runtime literally")
    void shouldKeepRunOptionsLiteral() {
      final var json = DevcontainerBuilder.builder()
          .image("example:1")
          .runArgs(List.of("--label=" + command()))
          .mounts(List.of(new Mount("source=" + command(), null)))
          .workspaceMount("target=" + command())
          .create();

      final var arguments = new Podman().createArguments(shellOptions(new DevcontainerOptions(), json), "name");

      assertLiteral(arguments, "--label=" + command(), "source=" + command(), "target=" + command());
    }

    @Test
    @DisplayName("build args and options reach the build literally")
    void shouldKeepBuildOptionsLiteral() {
      final var build = BuildBuilder.builder()
          .dockerfile("Dockerfile")
          .args(Map.of("A", command()))
          .options(List.of("--label=" + command()))
          .create();
      final var json = DevcontainerBuilder.builder().image("example:1").build(build).create();

      final var arguments = new Podman().buildArguments(shellOptions(new DevcontainerOptions(), json));

      assertLiteral(arguments, "A=" + command(), "--label=" + command());
    }

    @Test
    @DisplayName("the image reaches the pull literally")
    void shouldKeepImageLiteral() {
      final var options = new DevcontainerOptions();
      options.pull = true;
      final var json = DevcontainerBuilder.builder().image("example:" + command()).create();

      assertLiteral(new Podman().pullArguments(shellOptions(options, json)), "example:" + command());
    }

    @Test
    @DisplayName("dockerComposeFile, service and runServices reach the compose runtime literally")
    void shouldKeepComposeValuesLiteral() {
      final var json = DevcontainerBuilder.builder()
          .dockerComposeFile(List.of(command() + ".yml"))
          .service("app" + command())
          .runServices(List.of("db" + command()))
          .create();
      final var options = composeOptions(new DevcontainerOptions(), json, DEVCONTAINER_JSON);
      final var file = DEVCONTAINER_JSON.getParent().resolve(command() + ".yml").toString();
      final var tool = ComposeRuntime.DOCKER_COMPOSE.cli();

      assertLiteral(tool.createArguments(options, "name"), file, "app" + command(), "db" + command());
      assertLiteral(tool.attachArguments(options, "name"), file, "app" + command());
    }

    @Test
    @DisplayName("--shell from the command line is expanded for both kinds of session")
    void shouldExpandShellOption(final SystemProperties properties) {
      properties.set("user.home", "/home/user");
      final var options = new DevcontainerOptions();
      options.shell = "~/bin/zsh";
      final var json = DevcontainerBuilder.builder().image("example:1").service("app").create();

      assertAll(
          () -> assertEquals("/home/user/bin/zsh",
              new Podman().attachArguments(shellOptions(options, json), "name").getLast()),
          () -> assertEquals("/home/user/bin/zsh", ComposeRuntime.DOCKER_COMPOSE.cli()
              .attachArguments(composeOptions(options, json, DEVCONTAINER_JSON), "name").getLast()));
    }

    private Path marker() {
      return directory.resolve("marker");
    }

    // Leaves the marker behind when a host shell evaluates it.
    private String command() {
      return "$(touch " + marker() + ")";
    }

    private void assertLiteral(final List<String> arguments, final String... values) {
      assertAll(
          () -> assertTrue(arguments.containsAll(List.of(values)), arguments::toString),
          () -> assertFalse(Files.exists(marker()), "a value of the file ran on the host"));
    }

  }

  @Nested
  @DisplayName("devcontainer variables")
  class Variables {

    @Test
    @DisplayName("are substituted in the workspace fields")
    void shouldSubstituteWorkspace() {
      final var json = DevcontainerBuilder.builder()
          .workspaceMount("source=${localWorkspaceFolder},target=/w,type=bind")
          .workspaceFolder("/workspaces/${localWorkspaceFolderBasename}")
          .create();

      final var options = shellOptions(new DevcontainerOptions(), json);

      assertAll(
          () -> assertEquals("source=" + WORKSPACE + ",target=/w,type=bind", options.workspaceMount),
          () -> assertEquals("/workspaces/project", options.workingDir));
    }

    @Test
    @DisplayName("are substituted in the build before its paths are resolved")
    void shouldSubstituteBuild() {
      final var build = BuildBuilder.builder()
          .dockerfile("${localEnv:DF:Containerfile}")
          .context("${localEnv:CONTEXT:sub}")
          .args(Map.of("A", "${localEnv:TAG}"))
          .target("t${localEnv:TAG}")
          .cacheFrom(List.of("cache:${localEnv:TAG}"))
          .options(List.of("--label=${localEnv:TAG}"))
          .create();
      final var base = DEVCONTAINER_JSON.toAbsolutePath().getParent();

      final var options = shellOptions(new DevcontainerOptions(), DevcontainerBuilder.builder().build(build).create());

      assertAll(
          () -> assertEquals(base.resolve("Containerfile").toString(), options.containerfile),
          () -> assertEquals(base.resolve("sub").toString(), options.context),
          () -> assertIterableEquals(List.of("--build-arg", "A=1.2", "--target", "t1.2", "--cache-from", "cache:1.2",
              "--label=1.2"), options.runtimeBuildOptions));
    }

    @Test
    @DisplayName("are substituted in the image, environment, ports, user and run options")
    void shouldSubstituteRunConfiguration() {
      final var json = DevcontainerBuilder.builder()
          .image("example:${localEnv:TAG}")
          .containerEnv(Map.of("C", "${localEnv:TAG}"))
          .remoteEnv(Map.of("R", "${localEnv:TAG}"))
          .forwardPorts(List.of("${localEnv:PORT:8080}"))
          .appPort(List.of("${localEnv:PORT:9090}:90"))
          .remoteUser("${localEnv:NAME:node}")
          .runArgs(List.of("--label=${localEnv:TAG}"))
          .capAdd(List.of("${localEnv:CAP:SYS_PTRACE}"))
          .securityOpt(List.of("${localEnv:OPT:label=disable}"))
          .mounts(List.of(
              new Mount("source=${localEnv:TAG},target=/a", null),
              new Mount(null, new MountObject(MountType.volume, "v${localEnv:TAG}", "/b${localEnv:TAG}"))))
          .create();

      final var options = shellOptions(new DevcontainerOptions(), json);

      assertAll(
          () -> assertEquals("example:1.2", options.image),
          () -> assertIterableEquals(List.of("C=1.2"), options.variables),
          () -> assertIterableEquals(List.of("R=1.2"), options.remoteVariables),
          () -> assertIterableEquals(List.of("8080:8080", "9090:90"), options.ports),
          () -> assertEquals("node", options.remoteUser),
          () -> assertIterableEquals(List.of("--label=1.2", "--cap-add", "SYS_PTRACE", "--security-opt", "label=disable",
              "--mount", "source=1.2,target=/a", "--mount", "type=volume,source=v1.2,target=/b1.2"),
              options.runtimeRunOptions));
    }

    @Test
    @DisplayName("drop a port that substitutes to nothing")
    void shouldDropBlankPorts() {
      final var json = DevcontainerBuilder.builder()
          .forwardPorts(List.of("${localEnv:UNSET}", "8080"))
          .appPort(List.of("${localEnv:UNSET}"))
          .create();
      assertIterableEquals(List.of("8080:8080"), shellOptions(new DevcontainerOptions(), json).ports);
    }

    @Test
    @DisplayName("drop a mount that substitutes to nothing, with a warning")
    void shouldDropBlankMount(final SystemErr systemErr) {
      final var json = DevcontainerBuilder.builder()
          .mounts(List.of(new Mount("${localEnv:UNSET}", null)))
          .create();

      final var options = shellOptions(new DevcontainerOptions(), json);

      assertAll(
          () -> assertIterableEquals(List.of(), options.runtimeRunOptions),
          () -> assertTrue(systemErr.getText().contains("mount entry"), systemErr.getText()));
    }

    @Test
    @DisplayName("leave no flag without its value when an entry substitutes to nothing")
    void shouldDropFlagsOfBlankEntries() {
      final var unset = List.of("${localEnv:UNSET}");
      final var json = DevcontainerBuilder.builder()
          .build(BuildBuilder.builder().cacheFrom(unset).target("${localEnv:UNSET}").create())
          .capAdd(unset)
          .securityOpt(unset)
          .create();

      final var options = shellOptions(new DevcontainerOptions(), json);

      assertAll(
          () -> assertIterableEquals(List.of(), options.runtimeRunOptions),
          () -> assertIterableEquals(List.of(), options.runtimeBuildOptions));
    }

    @Test
    @DisplayName("are substituted on the compose path, with the file resolved afterwards")
    void shouldSubstituteCompose() {
      final var json = DevcontainerBuilder.builder()
          .dockerComposeFile(List.of("compose-${localEnv:TAG}.yml"))
          .service("app-${localEnv:TAG}")
          .runServices(List.of("db-${localEnv:TAG}"))
          .create();

      final var options = composeOptions(new DevcontainerOptions(), json, DEVCONTAINER_JSON);

      assertAll(
          () -> assertIterableEquals(List.of(DEVCONTAINER_JSON.toAbsolutePath().getParent()
              .resolve("compose-1.2.yml").toString()), options.file),
          () -> assertEquals("app-1.2", options.service),
          () -> assertIterableEquals(List.of("db-1.2"), options.runServices));
    }

  }

}
