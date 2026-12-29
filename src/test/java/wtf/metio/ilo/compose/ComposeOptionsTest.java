/*
 * SPDX-FileCopyrightText: The ilo Authors
 * SPDX-License-Identifier: 0BSD
 */
package wtf.metio.ilo.compose;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import wtf.metio.ilo.test.ClassTests;

import java.lang.reflect.Modifier;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("ComposeOptions")
class ComposeOptionsTest {

  @Test
  @DisplayName("has default constructor")
  void shouldHaveDefaultConstructor() {
    assertDoesNotThrow(() -> ClassTests.hasDefaultConstructor(ComposeOptions.class));
  }

  @ParameterizedTest
  @DisplayName("has public fields")
  @ValueSource(strings = {
      "runtime",
      "debug",
      "interactive",
      "build",
      "pull",
      "fresh",
      "overrideCommand",
      "shell",
      "runtimeOptions",
      "runtimePullOptions",
      "runtimeBuildOptions",
      "runtimeRunOptions",
      "runtimeCleanupOptions",
      "file",
      "arguments",
      "service"
  })
  void shouldHavePublicProperty(final String field) throws NoSuchFieldException {
    final var runtime = ComposeOptions.class.getDeclaredField(field);
    assertTrue(Modifier.isPublic(runtime.getModifiers()));
  }

  @ParameterizedTest
  @DisplayName("returns debug value")
  @ValueSource(booleans = {true, false})
  void shouldReturnDebugValue(final boolean value) {
    final var options = new ComposeOptions();
    options.debug = value;
    assertEquals(value, options.debug());
  }

  @Test
  @EnabledOnOs({OS.LINUX, OS.MAC})
  @DisplayName("expands on the host unless host expansion is switched off")
  void expanderFollowsHostExpansion() {
    final var options = new ComposeOptions();
    assertEquals("x", options.expander().expand("$(echo x)"));

    options.hostExpansion(false);
    assertEquals("$(echo x)", options.expander().expand("$(echo x)"));
  }

}
