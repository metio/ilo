/*
 * SPDX-FileCopyrightText: The ilo Authors
 * SPDX-License-Identifier: 0BSD
 */
package wtf.metio.ilo.shell;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;
import wtf.metio.ilo.test.ClassTests;

import java.lang.reflect.Modifier;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("ShellOptions")
class ShellOptionsTest {

  @Test
  @DisplayName("has default constructor")
  void shouldHaveDefaultConstructor() {
    assertDoesNotThrow(() -> ClassTests.hasDefaultConstructor(ShellOptions.class));
  }

  @ParameterizedTest
  @DisplayName("has public fields")
  @ValueSource(strings = {
      "runtime",
      "debug",
      "interactive",
      "pull",
      "containerfile",
      "hostname",
      "removeImage",
      "fresh",
      "overrideCommand",
      "updateRemoteUserUID",
      "remoteUser",
      "userMapping",
      "shell",
      "runtimeOptions",
      "runtimePullOptions",
      "runtimeBuildOptions",
      "runtimeRunOptions",
      "runtimeCleanupOptions",
      "volumes",
      "variables",
      "ports",
      "image",
      "mountProjectDir",
      "commands"
  })
  void shouldHavePublicProperty(final String field) throws NoSuchFieldException {
    final var runtime = ShellOptions.class.getDeclaredField(field);
    assertTrue(Modifier.isPublic(runtime.getModifiers()));
  }

  @ParameterizedTest
  @DisplayName("returns debug value")
  @ValueSource(booleans = {true, false})
  void shouldReturnDebugValue(final boolean value) {
    final var options = new ShellOptions();
    options.debug = value;
    assertEquals(value, options.debug());
  }

  @Test
  @DisplayName("overrides the image command by default")
  void overrideCommandDefaultsTrue() {
    final var command = CommandLine.populateCommand(new ShellCommand(), "image:test");
    assertTrue(command.options.overrideCommand);
  }

  @Test
  @DisplayName("--no-override-command opts out of the keepalive override")
  void noOverrideCommandDisablesOverride() {
    final var command = CommandLine.populateCommand(new ShellCommand(), "--no-override-command", "image:test");
    assertFalse(command.options.overrideCommand);
  }

  @Test
  @DisplayName("aligns the remote user UID by default")
  void updateRemoteUserUidDefaultsTrue() {
    final var command = CommandLine.populateCommand(new ShellCommand(), "image:test");
    assertTrue(command.options.updateRemoteUserUID);
  }

  @Test
  @DisplayName("--no-update-remote-user-uid opts out of aligning the user")
  void noUpdateRemoteUserUidOptsOut() {
    final var command = CommandLine.populateCommand(new ShellCommand(), "--no-update-remote-user-uid", "image:test");
    assertFalse(command.options.updateRemoteUserUID);
  }

  @Test
  @DisplayName("--remote-user selects the container user to align")
  void remoteUserSelectsUser() {
    final var command = CommandLine.populateCommand(new ShellCommand(), "--remote-user", "vscode", "image:test");
    assertEquals("vscode", command.options.remoteUser);
  }

  @Test
  @EnabledOnOs({OS.LINUX, OS.MAC})
  @DisplayName("expands on the host unless host expansion is switched off")
  void expanderFollowsHostExpansion() {
    final var options = new ShellOptions();
    assertEquals("x", options.expander().expand("$(echo x)"));

    options.hostExpansion(false);
    assertEquals("$(echo x)", options.expander().expand("$(echo x)"));
  }

}
