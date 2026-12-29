/*
 * SPDX-FileCopyrightText: The ilo Authors
 * SPDX-License-Identifier: 0BSD
 */
package wtf.metio.ilo.devcontainer;

import wtf.metio.ilo.utils.Strings;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Substitutes the host-side <a href="https://containers.dev/implementors/json_reference/#variables-in-devcontainerjson">
 * variables of the devcontainer specification</a>: {@code ${localEnv:NAME}}, {@code ${localEnv:NAME:default}},
 * {@code ${localWorkspaceFolder}} and {@code ${localWorkspaceFolderBasename}}. Everything else, including
 * shell syntax such as {@code $NAME} or {@code $(command)}, stays as written, and no process is started.
 */
final class DevcontainerVariables {

  // The default of a localEnv variable is everything after the second colon, so it may hold colons itself.
  private static final Pattern VARIABLE = Pattern.compile(
      "\\$\\{(?:localEnv:(?<name>[^:}]+)(?::(?<default>[^}]*))?|(?<folder>localWorkspaceFolder)(?<basename>Basename)?)}");

  private final Map<String, String> environment;
  private final Path localWorkspaceFolder;

  /**
   * @param environment          The environment variables of the host.
   * @param localWorkspaceFolder The host directory ilo runs in.
   */
  DevcontainerVariables(final Map<String, String> environment, final Path localWorkspaceFolder) {
    this.environment = environment;
    this.localWorkspaceFolder = localWorkspaceFolder.toAbsolutePath();
  }

  /**
   * Substitutes every variable in one pass: a substituted value is not scanned again.
   *
   * @param value The value to substitute, or null.
   * @return The substituted value, or null for null.
   */
  String substitute(final String value) {
    return Objects.isNull(value)
        ? null
        : VARIABLE.matcher(value).replaceAll(match -> Matcher.quoteReplacement(resolve(match)));
  }

  /**
   * Substitutes a list of values. An entry that is blank afterwards, such as an unset localEnv variable, is
   * left out: it would give the runtime a flag without its value.
   *
   * @param values The values to substitute, or null.
   * @return The substituted values, empty for null.
   */
  List<String> substitute(final List<String> values) {
    return Stream.ofNullable(values).flatMap(List::stream).map(this::substitute).filter(Strings::isNotBlank).toList();
  }

  private String resolve(final MatchResult match) {
    if (Objects.nonNull(match.group("name"))) {
      return Optional.ofNullable(environment.get(match.group("name")))
          .or(() -> Optional.ofNullable(match.group("default")))
          .orElse("");
    }
    if (Objects.nonNull(match.group("basename"))) {
      // The file system root has no name.
      return Objects.toString(localWorkspaceFolder.getFileName(), "");
    }
    return localWorkspaceFolder.toString();
  }

}
