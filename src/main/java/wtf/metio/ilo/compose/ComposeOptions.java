/*
 * SPDX-FileCopyrightText: The ilo Authors
 * SPDX-License-Identifier: 0BSD
 */
package wtf.metio.ilo.compose;

import picocli.CommandLine;
import wtf.metio.ilo.model.Options;
import wtf.metio.ilo.os.OSSupport;

import java.util.List;

public final class ComposeOptions implements Options {

  @CommandLine.Option(
      names = {"--runtime"},
      description = "Specify the runtime to use. If none is specified, use auto-selection.",
      converter = ComposeRuntimeConverter.class
  )
  public ComposeRuntime runtime;

  @CommandLine.Option(
      names = {"--interactive"},
      description = "Allocate a pseudo TTY or not.",
      defaultValue = "true",
      fallbackValue = "true",
      negatable = true
  )
  public boolean interactive;

  @CommandLine.Option(
      names = {"--debug"},
      description = "Print the runtime commands to stderr before executing them."
  )
  public boolean debug;

  @CommandLine.Option(
      names = {"--pull"},
      description = "Pull images before opening shell."
  )
  public boolean pull;

  @CommandLine.Option(
      names = {"--build"},
      description = "Build images before opening shell."
  )
  public boolean build;

  @CommandLine.Option(
      names = {"--fresh"},
      description = "Discard the reused services and start from a clean slate (recreate the containers)."
  )
  public boolean fresh;

  @CommandLine.Option(
      names = {"--keep-running"},
      description = "Leave the services running after the last session exits instead of stopping them. Maps to a devcontainer.json shutdownAction of 'none'."
  )
  public boolean keepRunningOnExit;

  @CommandLine.Option(
      names = {"--override-command"},
      negatable = true,
      defaultValue = "true",
      fallbackValue = "true",
      description = "Run the attached service with a keepalive so it stays up for reuse across terminals, stopping only when the last session exits (default). Use --no-override-command to instead rely on the service's own command from the compose file."
  )
  public boolean overrideCommand = true;

  @CommandLine.Option(
      names = {"--shell"},
      description = "The shell to run when attaching interactively without a command.",
      defaultValue = "/bin/sh"
  )
  public String shell;

  @CommandLine.Option(
      names = {"--file"},
      description = "Specify the docker-compose.yml/footloose.yaml file to use.",
      defaultValue = "docker-compose.yml"
  )
  public List<String> file;

  @CommandLine.Option(
      names = {"--runtime-option"},
      description = "Options for the selected compose runtime itself."
  )
  public List<String> runtimeOptions;

  @CommandLine.Option(
      names = {"--runtime-pull-option"},
      description = "Options for the pull command of the selected compose runtime."
  )
  public List<String> runtimePullOptions;

  @CommandLine.Option(
      names = {"--runtime-build-option"},
      description = "Options for the build command of the selected compose runtime."
  )
  public List<String> runtimeBuildOptions;

  @CommandLine.Option(
      names = {"--runtime-run-option"},
      description = "Options for the run command of the selected compose runtime."
  )
  public List<String> runtimeRunOptions;

  @CommandLine.Option(
      names = {"--runtime-cleanup-option"},
      description = "Options for the cleanup command of the selected compose runtime."
  )
  public List<String> runtimeCleanupOptions;

  @CommandLine.Parameters(
      index = "0",
      description = "The compose service to attach to (the first positional argument, default 'dev'). "
          + "Note: 'ilo compose ls' means the service named 'ls', not 'run ls in the dev service'.",
      defaultValue = "dev"
  )
  public String service;

  @CommandLine.Option(
      names = {"--run-service"},
      description = "Additional service to bring up alongside the attached service (repeatable). Maps to devcontainer.json runServices."
  )
  public List<String> runServices;

  @CommandLine.Parameters(
      index = "1..*",
      description = "Command to run in the service instead of the interactive shell (everything after "
          + "the service name). When given, --shell is ignored."
  )
  public List<String> arguments;

  // Whether option values are expanded by the host shell. A command that takes values from a project file
  // resolves them itself and switches this off, so nothing in that file reaches a host shell. Not a
  // command-line option.
  private boolean hostExpansion = true;

  public void hostExpansion(final boolean hostExpansion) {
    this.hostExpansion = hostExpansion;
  }

  public OSSupport.Expander expander() {
    return hostExpansion ? OSSupport.expander() : OSSupport.literal();
  }

  @Override
  public boolean debug() {
    return debug;
  }

}
