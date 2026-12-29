/*
 * SPDX-FileCopyrightText: The ilo Authors
 * SPDX-License-Identifier: 0BSD
 */
package wtf.metio.ilo.devcontainer;

import wtf.metio.devcontainer.Build;
import wtf.metio.devcontainer.Devcontainer;
import wtf.metio.devcontainer.Mount;
import wtf.metio.devcontainer.MountObject;
import wtf.metio.devcontainer.ShutdownAction;
import wtf.metio.devcontainer.UserEnvProbe;
import wtf.metio.ilo.compose.ComposeOptions;
import wtf.metio.ilo.os.OSSupport;
import wtf.metio.ilo.shell.ShellOptions;
import wtf.metio.ilo.shell.ShellVolumeBehavior;
import wtf.metio.ilo.utils.Strings;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

final class DevcontainerOptionsMapper {

  // Every string of the file is resolved here with the specification's own variables, and --shell, the one
  // free-form value from the command line, with the host shell. Host expansion is then switched off so no
  // value of the file is evaluated on the host.
  static ShellOptions shellOptions(final DevcontainerOptions options, final Devcontainer devcontainer,
      final Path devcontainerJson, final DevcontainerVariables variables) {
    final var opts = new ShellOptions();
    opts.hostExpansion(false);
    opts.interactive = true;
    opts.missingVolumes = ShellVolumeBehavior.CREATE;
    opts.debug = options.debug;
    opts.pull = options.pull;
    opts.removeImage = options.removeImage;
    opts.fresh = options.fresh;
    // The devcontainer spec's overrideCommand defaults to true; only an explicit false opts out.
    opts.overrideCommand = !Boolean.FALSE.equals(devcontainer.overrideCommand());
    opts.shell = OSSupport.expander().expand(options.shell);
    opts.runtime = options.shellRuntime;
    opts.mountProjectDir = options.mountProjectDir;
    opts.remoteUser = user(devcontainer, variables).orElse(null);
    // The devcontainer spec's updateRemoteUserUID defaults to true; only an explicit false opts out.
    opts.updateRemoteUserUID = !Boolean.FALSE.equals(devcontainer.updateRemoteUserUID());
    opts.image = variables.substitute(devcontainer.image());
    opts.workingDir = variables.substitute(devcontainer.workspaceFolder());
    // build.dockerfile and build.context are relative to the devcontainer.json file, so they are
    // resolved against its directory and made absolute: ilo runs the build from its own working
    // directory, which is not necessarily where the devcontainer.json lives (e.g. a .devcontainer/
    // subfolder), so a verbatim relative path would point at the wrong place.
    final var baseDir = devcontainerJson.toAbsolutePath().getParent();
    opts.context = baseDir.resolve(Optional.ofNullable(devcontainer.build())
            .map(Build::context)
            .map(variables::substitute)
            .filter(Strings::isNotBlank)
            .orElse("."))
        .normalize()
        .toString();
    opts.containerfile = Optional.ofNullable(devcontainer.build())
        .map(Build::dockerfile)
        .map(variables::substitute)
        .filter(Strings::isNotBlank)
        .map(dockerfile -> baseDir.resolve(dockerfile).normalize().toString())
        .orElse("");
    opts.ports = ports(devcontainer, variables);
    opts.variables = environment(devcontainer.containerEnv(), variables);
    opts.remoteVariables = environment(devcontainer.remoteEnv(), variables);
    opts.shellArguments = shellArguments(devcontainer.userEnvProbe());
    opts.workspaceMount = variables.substitute(devcontainer.workspaceMount());
    // The spec's shutdownAction defaults to stopping; only 'none' keeps the container up on exit.
    opts.keepRunningOnExit = ShutdownAction.none == devcontainer.shutdownAction();
    opts.runtimeBuildOptions = buildOptions(devcontainer.build(), variables);
    opts.runtimeRunOptions = runOptions(devcontainer, variables);
    return opts;
  }

  // forwardPorts entries become '--publish' values; appPort entries are passed through unchanged.
  private static List<String> ports(final Devcontainer devcontainer, final DevcontainerVariables variables) {
    return Stream.concat(
            variables.substitute(devcontainer.forwardPorts()).stream()
                .map(DevcontainerOptionsMapper::publishSpec)
                .filter(Objects::nonNull),
            variables.substitute(devcontainer.appPort()).stream())
        .toList();
  }

  // Turns a forwardPorts entry into a '--publish' value: a bare port is published 1:1, and a numeric
  // 'hostPort:containerPort' is kept verbatim. A 'service:port' form (a non-numeric host) is a
  // Compose-only concept naming another service; for a single container it has no meaning and would
  // become a '--publish' the runtime rejects, so it is dropped with a warning instead.
  private static String publishSpec(final String forwardPort) {
    final var colon = forwardPort.indexOf(':');
    if (colon < 0) {
      return forwardPort + ":" + forwardPort;
    }
    if (forwardPort.substring(0, colon).matches("\\d+")) {
      return forwardPort;
    }
    System.err.println("ilo ignores the forwardPorts entry '" + forwardPort + "': a 'service:port' form "
        + "only applies to a Compose-based devcontainer, not a single-container one.");
    return null;
  }

  // Turns a name/value map (containerEnv or remoteEnv) into 'NAME=VALUE' pairs. An entry without a
  // value is dropped — rather than passed through as the literal 'NAME=null' — and a warning names it
  // so the drop is not mistaken for success.
  private static List<String> environment(final Map<String, String> env, final DevcontainerVariables variables) {
    Stream.ofNullable(env)
        .flatMap(map -> map.entrySet().stream())
        .filter(entry -> Objects.isNull(entry.getValue()))
        .forEach(entry -> System.err.println("ilo ignores the devcontainer environment variable '"
            + entry.getKey() + "' because it has no value."));
    return Stream.ofNullable(env)
        .flatMap(map -> map.entrySet().stream())
        .filter(entry -> Objects.nonNull(entry.getValue()))
        .map(entry -> entry.getKey() + "=" + variables.substitute(entry.getValue()))
        .toList();
  }

  // Each 'mounts' entry becomes a '--mount <spec>' run option. The string form already carries the
  // Docker '--mount' syntax and is forwarded verbatim; the object form is rendered from its fields so
  // the declared type is honored and a source-less (anonymous volume) entry is still emitted.
  private static List<String> mounts(final Devcontainer devcontainer, final DevcontainerVariables variables) {
    return Stream.ofNullable(devcontainer.mounts())
        .flatMap(Collection::stream)
        .map(mount -> asMount(mount, variables))
        .filter(Objects::nonNull)
        .flatMap(spec -> Stream.of("--mount", spec))
        .toList();
  }

  private static String asMount(final Mount mount, final DevcontainerVariables variables) {
    final var spec = Optional.ofNullable(variables.substitute(mount.string()))
        .filter(Strings::isNotBlank)
        .or(() -> Optional.ofNullable(mount.object()).map(object -> asMountSpec(object, variables)))
        .filter(Strings::isNotBlank)
        .orElse(null);
    if (Objects.isNull(spec)) {
      System.err.println("ilo ignores a devcontainer.json mount entry that is blank or has no type, source, or target.");
    }
    return spec;
  }

  private static String asMountSpec(final MountObject mount, final DevcontainerVariables variables) {
    final var fields = new ArrayList<String>();
    Optional.ofNullable(mount.type()).ifPresent(type -> fields.add("type=" + type));
    Optional.ofNullable(variables.substitute(mount.source())).filter(Strings::isNotBlank).ifPresent(source -> fields.add("source=" + source));
    Optional.ofNullable(variables.substitute(mount.target())).filter(Strings::isNotBlank).ifPresent(target -> fields.add("target=" + target));
    return String.join(",", fields);
  }

  // userEnvProbe controls how the user's shell environment is sourced for the interactive shell; it
  // maps to the shell's login ('-l') and interactive ('-i') arguments. An unset probe adds nothing,
  // so a minimal '/bin/sh' is not handed flags it may not understand.
  private static List<String> shellArguments(final UserEnvProbe probe) {
    if (Objects.isNull(probe)) {
      return List.of();
    }
    return switch (probe) {
      case loginInteractiveShell -> List.of("-l", "-i");
      case loginShell -> List.of("-l");
      case interactiveShell -> List.of("-i");
      case none -> List.of();
    };
  }

  // build.args -> --build-arg NAME=VALUE, build.target -> --target, build.cacheFrom -> --cache-from,
  // build.options -> appended verbatim (they are already build-command CLI arguments).
  private static List<String> buildOptions(final Build build, final DevcontainerVariables variables) {
    final var args = new ArrayList<String>();
    if (Objects.nonNull(build)) {
      Optional.ofNullable(build.args()).ifPresent(map -> map.forEach((key, value) -> {
        args.add("--build-arg");
        args.add(key + "=" + variables.substitute(value));
      }));
      Optional.ofNullable(variables.substitute(build.target())).filter(target -> !target.isBlank()).ifPresent(target -> {
        args.add("--target");
        args.add(target);
      });
      variables.substitute(build.cacheFrom()).forEach(cache -> {
        args.add("--cache-from");
        args.add(cache);
      });
      args.addAll(variables.substitute(build.options()));
    }
    return args;
  }

  // runArgs are forwarded verbatim, followed by the dedicated run-configuration knobs. The run-as user
  // is not added here: it is carried by shellOptions.remoteUser and applied by the resolved user mapping
  // (which also aligns its UID/GID with the host), so it is handled once for the shell and devcontainer.
  private static List<String> runOptions(final Devcontainer devcontainer, final DevcontainerVariables variables) {
    final var args = new ArrayList<String>();
    args.addAll(variables.substitute(devcontainer.runArgs()));
    if (Boolean.TRUE.equals(devcontainer.init())) {
      args.add("--init");
    }
    if (Boolean.TRUE.equals(devcontainer.privileged())) {
      args.add("--privileged");
    }
    variables.substitute(devcontainer.capAdd()).forEach(capability -> {
      args.add("--cap-add");
      args.add(capability);
    });
    variables.substitute(devcontainer.securityOpt()).forEach(option -> {
      args.add("--security-opt");
      args.add(option);
    });
    args.addAll(mounts(devcontainer, variables));
    return args;
  }

  // containerUser overrides all in-container operations; remoteUser is the fallback for the shell.
  private static Optional<String> user(final Devcontainer devcontainer, final DevcontainerVariables variables) {
    return Optional.ofNullable(variables.substitute(devcontainer.containerUser()))
        .filter(user -> !user.isBlank())
        .or(() -> Optional.ofNullable(variables.substitute(devcontainer.remoteUser())).filter(user -> !user.isBlank()));
  }

  static ComposeOptions composeOptions(final DevcontainerOptions options, final Devcontainer devcontainer,
      final Path devcontainerJson, final DevcontainerVariables variables) {
    final var opts = new ComposeOptions();
    opts.hostExpansion(false);
    opts.interactive = true;
    // dockerComposeFile entries are declared relative to the directory holding the devcontainer.json,
    // so each is resolved against that directory. The base is made absolute first so a bare filename
    // (no parent) still yields a directory to resolve against.
    final var baseDir = devcontainerJson.toAbsolutePath().getParent();
    opts.file = variables.substitute(devcontainer.dockerComposeFile()).stream()
        .map(baseDir::resolve)
        .map(Path::toString)
        .toList();
    opts.service = variables.substitute(devcontainer.service());
    opts.runServices = variables.substitute(devcontainer.runServices());
    opts.shell = OSSupport.expander().expand(options.shell);
    opts.fresh = options.fresh;
    opts.debug = options.debug;
    opts.pull = options.pull;
    // The spec's shutdownAction defaults to stopping; only 'none' keeps the services up on exit.
    opts.keepRunningOnExit = ShutdownAction.none == devcontainer.shutdownAction();
    // The devcontainer spec's overrideCommand defaults to true; only an explicit false opts out.
    opts.overrideCommand = !Boolean.FALSE.equals(devcontainer.overrideCommand());
    opts.runtime = options.composeRuntime;
    return opts;
  }

  private DevcontainerOptionsMapper() {
    // utility class
  }

}
