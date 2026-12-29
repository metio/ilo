/*
 * SPDX-FileCopyrightText: The ilo Authors
 * SPDX-License-Identifier: 0BSD
 */
package wtf.metio.ilo.acceptance;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("parse errors")
class ParseErrorAcceptanceTest extends CLI_TCK {

  private StringWriter errors;

  @BeforeEach
  void captureErrors() {
    errors = new StringWriter();
    cmd.setErr(new PrintWriter(errors));
  }

  // '{' is broken syntax, '[]' is valid JSON of the wrong shape.
  @ParameterizedTest
  @ValueSource(strings = {"{", "[]"})
  @DisplayName("names the devcontainer JSON file and exits 109 for an invalid devcontainer.json")
  void invalidDevcontainer(final String content, @TempDir final Path directory) throws IOException {
    final var json = Files.writeString(directory.resolve("devcontainer.json"), content);

    final var exitCode = cmd.execute("devcontainer", json.toAbsolutePath().toString());

    assertAll("invalid devcontainer.json",
        () -> assertEquals(109, exitCode, "exitCode"),
        () -> assertTrue(errors.toString().contains("devcontainer JSON"), errors.toString()));
  }

  @Test
  @DisplayName("names the devfile YAML file and exits 109 for a malformed devfile.yaml")
  void malformedDevfile(@TempDir final Path directory) throws IOException {
    final var yaml = Files.writeString(directory.resolve("devfile.yaml"), "components: [never closed");

    final var exitCode = cmd.execute("devfile", yaml.toAbsolutePath().toString());

    assertAll("malformed devfile.yaml",
        () -> assertEquals(109, exitCode, "exitCode"),
        () -> assertTrue(errors.toString().contains("devfile YAML"), errors.toString()),
        () -> assertFalse(errors.toString().contains("devcontainer"), errors.toString()));
  }

}
