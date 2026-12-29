/*
 * SPDX-FileCopyrightText: The ilo Authors
 * SPDX-License-Identifier: 0BSD
 */
package wtf.metio.ilo.shell;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import uk.org.webcompere.systemstubs.jupiter.SystemStubsExtension;
import uk.org.webcompere.systemstubs.properties.SystemProperties;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("ShellContainer")
@ExtendWith(SystemStubsExtension.class)
class ShellContainerTest {

  private static final String PROJECT = "/home/user/my-project";

  private ShellOptions options() {
    final var options = new ShellOptions();
    options.image = "alpine:3";
    return options;
  }

  @ParameterizedTest
  @DisplayName("derives a readable slug from the project directory")
  @CsvSource({
      "/home/user/my-project, my-project",
      "/srv/App_1.2, app_1.2",
      "/x/My Proj!, my-proj",
      "/x/!leading, leading",
      "/data/--weird--, weird",
      "/x/---, project",
      "/, project"
  })
  void shouldDeriveSlug(final String projectDir, final String expected) {
    assertEquals(expected, ShellContainer.slug(projectDir));
  }

  @Test
  @DisplayName("names the container ilo-<slug>-<hash>")
  void shouldName() {
    final var name = ShellContainer.name(options(), PROJECT);
    assertTrue(name.matches("ilo-my-project-[0-9a-f]{12}"), () -> "unexpected name: " + name);
  }

  @Test
  @DisplayName("fingerprint is stable for the same definition")
  void shouldBeStable() {
    assertEquals(ShellContainer.fingerprint(options(), PROJECT), ShellContainer.fingerprint(options(), PROJECT));
  }

  @Test
  @DisplayName("fingerprint ignores the session ID, so later runs reuse the container")
  void shouldIgnoreSessionId() {
    final var first = options();
    first.sessionId("first");
    final var second = options();
    second.sessionId("second");
    assertEquals(ShellContainer.fingerprint(first, PROJECT), ShellContainer.fingerprint(second, PROJECT));
  }

  @Test
  @DisplayName("fingerprint changes with the image")
  void shouldChangeWithImage() {
    final var other = options();
    other.image = "ubuntu:24.04";
    assertNotEquals(ShellContainer.fingerprint(options(), PROJECT), ShellContainer.fingerprint(other, PROJECT));
  }

  @Test
  @DisplayName("fingerprint changes with the run configuration")
  void shouldChangeWithRunConfig() {
    final var other = options();
    other.variables = List.of("KEY=value");
    assertNotEquals(ShellContainer.fingerprint(options(), PROJECT), ShellContainer.fingerprint(other, PROJECT));
  }

  @Test
  @DisplayName("fingerprint changes with the workspace mount")
  void shouldChangeWithWorkspaceMount() {
    final var other = options();
    other.workspaceMount = "type=bind,source=/host,target=/w";
    assertNotEquals(ShellContainer.fingerprint(options(), PROJECT), ShellContainer.fingerprint(other, PROJECT));
  }

  @Test
  @DisplayName("fingerprint changes when the keepalive override is toggled")
  void shouldChangeWithOverrideCommand() {
    final var other = options();
    other.overrideCommand = false;
    assertNotEquals(ShellContainer.fingerprint(options(), PROJECT), ShellContainer.fingerprint(other, PROJECT));
  }

  @Test
  @DisplayName("fingerprint changes with the extra identity source")
  void shouldChangeWithIdentitySource() {
    final var other = options();
    other.identitySource("postCreateCommand: npm install");
    assertNotEquals(ShellContainer.fingerprint(options(), PROJECT), ShellContainer.fingerprint(other, PROJECT));
  }

  @Test
  @DisplayName("fingerprint is computed over expanded option values, so a changed expansion recreates")
  void fingerprintExpandsValues(final SystemProperties properties) {
    final var options = options();
    options.volumes = List.of("~/cache:/cache");

    properties.set("user.home", "/home/alice");
    final var alice = ShellContainer.fingerprint(options, PROJECT);
    properties.set("user.home", "/home/bob");
    final var bob = ShellContainer.fingerprint(options, PROJECT);

    assertNotEquals(alice, bob);
  }

  @Test
  @DisplayName("fingerprint matches for values that expand to the same result")
  void fingerprintEqualForEquivalentExpansions(final SystemProperties properties) {
    properties.set("user.home", "/home/alice");
    final var withTilde = options();
    withTilde.volumes = List.of("~/cache:/cache");
    final var expanded = options();
    expanded.volumes = List.of("/home/alice/cache:/cache");

    assertEquals(ShellContainer.fingerprint(withTilde, PROJECT), ShellContainer.fingerprint(expanded, PROJECT));
  }

  @Test
  @DisplayName("fingerprint changes when the Containerfile contents change")
  void shouldChangeWithContainerfileContents(@TempDir final Path directory) throws IOException {
    final var containerfile = directory.resolve("Containerfile");
    Files.writeString(containerfile, "FROM alpine:3\n");
    final var options = options();
    options.containerfile = containerfile.toString();
    final var before = ShellContainer.fingerprint(options, PROJECT);

    Files.writeString(containerfile, "FROM alpine:3\nRUN echo changed\n");
    final var after = ShellContainer.fingerprint(options, PROJECT);

    assertNotEquals(before, after);
  }

  @Test
  @DisplayName("fingerprint changes once a volume dropped by WARN becomes mountable")
  void shouldRecreateWhenDroppedVolumeAppears(@TempDir final Path tempDir) throws IOException {
    final var missing = tempDir.resolve("cache");
    final var options = options();
    options.missingVolumes = ShellVolumeBehavior.WARN;
    options.volumes = List.of(missing + ":/cache");
    final var before = ShellContainer.fingerprint(options, PROJECT);
    Files.createDirectories(missing);
    final var after = ShellContainer.fingerprint(options, PROJECT);
    assertNotEquals(before, after);
  }

  @Test
  @DisplayName("fingerprint is stable when CREATE makes a missing volume directory")
  void shouldKeepIdentityWhenCreateMakesDirectory(@TempDir final Path tempDir) throws IOException {
    final var missing = tempDir.resolve("cache");
    final var options = options();
    options.missingVolumes = ShellVolumeBehavior.CREATE;
    options.volumes = List.of(missing + ":/cache");
    final var before = ShellContainer.fingerprint(options, PROJECT);
    Files.createDirectories(missing);
    assertEquals(before, ShellContainer.fingerprint(options, PROJECT));
  }

  @Test
  @EnabledOnOs({OS.LINUX, OS.MAC})
  @DisplayName("runs nothing on the host for literal options")
  void fingerprintKeepsLiteralValues(@TempDir final Path directory) {
    final var marker = directory.resolve("marker");
    final var command = "$(touch " + marker + ")";
    final var options = options();
    options.hostExpansion(false);
    options.image = "example:" + command;
    options.variables = List.of("X=" + command);
    options.runtimeRunOptions = List.of(command);

    assertEquals(ShellContainer.name(options, PROJECT), ShellContainer.name(options, PROJECT));
    assertFalse(Files.exists(marker), "a literal value ran on the host");
  }

}
