/*
 * SPDX-FileCopyrightText: The ilo Authors
 * SPDX-License-Identifier: 0BSD
 */
package wtf.metio.ilo.devcontainer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertIterableEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

@DisplayName("DevcontainerVariables")
class DevcontainerVariablesTest {

  private static final Path FOLDER = Paths.get("/home/user/project").toAbsolutePath();

  private final DevcontainerVariables variables = new DevcontainerVariables(
      Map.of("SET", "value", "EMPTY", "", "SPECIAL", "a$1\\b${localEnv:SET}"), FOLDER);

  @ParameterizedTest
  @DisplayName("substitutes localEnv")
  @CsvSource(textBlock = """
      ${localEnv:SET},                    value
      ${localEnv:SET:default},            value
      ${localEnv:UNSET},                  ''
      ${localEnv:UNSET:default},          default
      ${localEnv:UNSET:},                 ''
      ${localEnv:UNSET:http://host:80/x}, http://host:80/x
      ${localEnv:EMPTY:default},          ''
      a-${localEnv:SET}-${localEnv:SET}-b, a-value-value-b
      """)
  void shouldSubstituteLocalEnv(final String value, final String expected) {
    assertEquals(expected, variables.substitute(value));
  }

  @Test
  @DisplayName("substitutes the workspace folder and its name")
  void shouldSubstituteWorkspaceFolder() {
    assertEquals(FOLDER + ":/workspaces/project",
        variables.substitute("${localWorkspaceFolder}:/workspaces/${localWorkspaceFolderBasename}"));
  }

  @Test
  @DisplayName("substitutes an empty name for the file system root")
  void shouldHandleRootFolder() {
    final var root = new DevcontainerVariables(Map.of(), FOLDER.getRoot());
    assertEquals("", root.substitute("${localWorkspaceFolderBasename}"));
  }

  @Test
  @DisplayName("inserts a value verbatim and does not scan it again")
  void shouldNotRescan() {
    assertEquals("a$1\\b${localEnv:SET}", variables.substitute("${localEnv:SPECIAL}"));
  }

  @ParameterizedTest
  @DisplayName("keeps everything else as written")
  @ValueSource(strings = {
      "${containerEnv:PATH}",
      "${containerWorkspaceFolder}",
      "${devcontainerId}",
      "${localEnv:}",
      "${SET}",
      "$SET",
      "$HOME",
      "$(echo x)",
      "`echo x`",
      "~/x",
      ""
  })
  void shouldKeepOtherSyntax(final String value) {
    assertEquals(value, variables.substitute(value));
  }

  @Test
  @DisplayName("substitutes lists and tolerates absent values")
  void shouldHandleListsAndNull() {
    assertAll(
        () -> assertIterableEquals(List.of("value", "x"), variables.substitute(List.of("${localEnv:SET}", "x"))),
        () -> assertIterableEquals(List.of(), variables.substitute((List<String>) null)),
        () -> assertNull(variables.substitute((String) null)));
  }

}
