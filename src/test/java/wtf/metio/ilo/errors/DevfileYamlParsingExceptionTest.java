/*
 * SPDX-FileCopyrightText: The ilo Authors
 * SPDX-License-Identifier: 0BSD
 */
package wtf.metio.ilo.errors;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

@DisplayName("DevfileYamlParsingException")
class DevfileYamlParsingExceptionTest {

  @Test
  @DisplayName("has correct exit code and message")
  void exception() {
    final var exception = new DevfileYamlParsingException(new RuntimeException());
    assertAll("exception",
        () -> assertEquals(109, exception.getExitCode(), "exitCode"),
        () -> assertEquals("The devfile YAML file could not be parsed. Make sure it contains valid YAML.", exception.getMessage(), "message"));
  }

}
