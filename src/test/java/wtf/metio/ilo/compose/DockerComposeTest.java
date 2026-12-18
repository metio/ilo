/*
 * SPDX-FileCopyrightText: The ilo Authors
 * SPDX-License-Identifier: 0BSD
 */
package wtf.metio.ilo.compose;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import wtf.metio.ilo.test.CliToolTCK;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

@DisplayName("DockerCompose")
class DockerComposeTest extends CliToolTCK<ComposeOptions, ComposeCLI> {

  @Override
  public ComposeCLI tool() {
    return new DockerCompose();
  }

  @Override
  protected ComposeOptions options() {
    return new ComposeOptions();
  }

  @Override
  protected String name() {
    return "docker-compose";
  }

  @Test
  @DisplayName("passes an explicit command verbatim, without host-expanding it")
  void attachCommandIsNotHostExpanded() {
    final var options = options();
    options.service = "app";
    options.arguments = List.of("sh", "-c", "echo $HOME");
    final var arguments = tool().attachArguments(options, "ilo-test");
    // '$HOME' must reach the container literally, not be replaced by the host's home directory.
    assertEquals(List.of("app", "sh", "-c", "echo $HOME"), arguments.subList(arguments.size() - 4, arguments.size()));
  }

}
