/*
 * SPDX-FileCopyrightText: The ilo Authors
 * SPDX-License-Identifier: 0BSD
 */
package wtf.metio.ilo.shell;

import wtf.metio.ilo.cli.ContainerState;
import wtf.metio.ilo.model.CliTool;

import java.util.List;
import java.util.function.Function;

public interface ShellCLI extends CliTool<ShellOptions> {

  /**
   * Reports the container's state by running its probe command line and interpreting the output. The
   * docker family pre-filters the listing to one container and emits a bare state word, so the default
   * delegates to {@link ContainerState#fromProbe}; a runtime whose listing cannot be filtered or
   * templated (Apple's {@code container}) overrides this to select and read the entry itself.
   *
   * @param options       The options to use.
   * @param containerName The reused name of the session's container.
   * @param capture       Runs a command line and returns its standard output.
   * @return The observed state.
   */
  default ContainerState probeState(final ShellOptions options, final String containerName,
      final Function<List<String>, String> capture) {
    return ContainerState.fromProbe(capture.apply(probeArguments(options, containerName)));
  }

  /**
   * Lists the names of this project's stale (stopped, ilo-managed) containers to remove. The docker
   * family filters server-side and prints one name per line, so the default splits that output; a
   * runtime that cannot filter its listing (Apple's {@code container}) overrides this to select the
   * entries itself.
   *
   * @param options    The options to use.
   * @param projectDir The absolute project directory, matched against the {@code ilo.project} label.
   * @param capture    Runs a command line and returns its standard output.
   * @return The names of this project's stale containers.
   */
  default List<String> staleContainers(final ShellOptions options, final String projectDir,
      final Function<List<String>, String> capture) {
    return nonBlankLines(capture.apply(staleContainersArguments(options, projectDir)));
  }

  /**
   * Lists the containers this invocation created, in any state, matched by the {@code ilo.session}
   * label. A runtime that cannot filter its listing (Apple's {@code container}) overrides this to
   * select the entries itself.
   *
   * @param options The options to use, holding the session ID.
   * @param capture Runs a command line and returns its standard output.
   * @return The IDs of the containers this invocation created.
   */
  default List<String> createdContainers(final ShellOptions options,
      final Function<List<String>, String> capture) {
    return nonBlankLines(capture.apply(createdContainersArguments(options)));
  }

  private static List<String> nonBlankLines(final String output) {
    return output.lines().map(String::strip).filter(line -> !line.isBlank()).toList();
  }

  /**
   * Resolves how this runtime aligns the container user with the host user so files written into the
   * mounted project stay owned by the caller. Podman and nerdctl map the container's root to the host
   * user already and use a keep-id namespace for a non-root user; {@link Docker} overrides this to
   * account for its lack of a default user namespace.
   *
   * @param enabled    Whether {@code --update-remote-user-uid} is in effect.
   * @param remoteUser The container user, or {@code null} for the image's default (root) user.
   * @param capture    Runs a command line and returns its standard output, used to probe the runtime.
   * @return The mapping to apply.
   */
  default RemoteUserMapping remoteUserMapping(final boolean enabled, final String remoteUser,
      final Function<List<String>, String> capture) {
    return RemoteUserMapping.resolve(false, false, remoteUser, enabled);
  }

  /**
   * Whether this runtime supports pinning a keep-id user namespace to a specific UID/GID
   * ({@code --userns=keep-id:uid=…,gid=…}). Only podman does; the others use a plain keep-id, which
   * aligns a container user only when its UID already matches the host UID.
   *
   * @return Whether {@code keep-id:uid=…,gid=…} is supported.
   */
  default boolean supportsKeepIdUid() {
    return false;
  }

  /**
   * Whether this runtime's {@code run} accepts {@code --hostname}. Apple's {@code container} has no
   * such flag, so it overrides this to {@code false} and a configured hostname is dropped (with a
   * warning) rather than emitted as an unsupported flag.
   *
   * @return Whether {@code --hostname} is supported on container creation.
   */
  default boolean supportsHostname() {
    return true;
  }

  /**
   * Builds a non-interactive {@code exec} into the running container, used to run an in-container
   * lifecycle command. The command is passed verbatim — it is not expanded on the host, so any
   * variables or globs in it are resolved inside the container where they are meant to apply.
   *
   * @param options       The options to use.
   * @param containerName The reused name of the session's container.
   * @param command       The command line to run inside the container.
   * @return The {@code exec} command line.
   */
  List<String> execArguments(ShellOptions options, String containerName, List<String> command);

  /**
   * Builds a command that lists the names of this project's stopped, ilo-managed containers, so that
   * stale ones left over from an earlier configuration can be removed. Running containers are
   * excluded so a session active in another terminal is never torn down.
   *
   * @param options    The options to use.
   * @param projectDir The absolute project directory, matched against the {@code ilo.project} label.
   * @return The listing command line.
   */
  List<String> staleContainersArguments(ShellOptions options, String projectDir);

  /**
   * Builds a command that lists the IDs of the containers this invocation created. The ID, unlike the
   * name, never refers to a container another terminal creates in the meantime.
   *
   * @param options The options to use, holding the session ID.
   * @return The listing command line.
   */
  List<String> createdContainersArguments(ShellOptions options);

  /**
   * Builds a command that lists the processes running inside the session's container, used to tell
   * whether another terminal still has it open. The container's keepalive runs as PID 1 with its
   * sleep as a direct child; every attached session is an {@code exec}'d process that is neither, so
   * an open session is detected from the runtime alone, without any host-side bookkeeping.
   *
   * @param options       The options to use.
   * @param containerName The reused name of the session's container.
   * @return The process-listing command line.
   */
  List<String> processesArguments(ShellOptions options, String containerName);

  /**
   * Builds a command that reports the host PID of the container's main process ({@code PID 1} inside
   * the container). When the keepalive is off there is no command marker to recognise the container's
   * own process in {@code top} output, and a runtime whose {@code top} reports host PIDs (Docker) shows
   * it at its host PID rather than {@code 1}; this lets the session ref-count exclude it anyway.
   *
   * @param options       The options to use.
   * @param containerName The reused name of the session's container.
   * @return The inspect command line yielding the main process's host PID.
   */
  List<String> mainPidArguments(ShellOptions options, String containerName);

}
