/*
 * SPDX-FileCopyrightText: The ilo Authors
 * SPDX-License-Identifier: 0BSD
 */
package wtf.metio.ilo.shell;

import wtf.metio.ilo.cli.ContainerNaming;
import wtf.metio.ilo.os.OSSupport;
import wtf.metio.ilo.utils.Strings;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Objects;

/**
 * Derives the name of a session's container. The name is {@code ilo-<slug>-<fingerprint>}: the slug
 * is the (sanitised) project directory name for readability in {@code docker ps}, and the fingerprint
 * is a hash of everything that defines the container — the project path, the image and build inputs
 * (including the Containerfile's contents), the run configuration, and any extra identity source (for
 * a devcontainer, the {@code devcontainer.json} itself). Any change to those produces a new name, so
 * a reused container is always one built from the exact same definition; a changed definition yields a
 * fresh container instead of silently reusing a stale one.
 */
final class ShellContainer {

  // Separator used to join the fingerprint fields before they are hashed into the container name.
  private static final String SEPARATOR = " ";

  static String name(final ShellOptions options, final String projectDir) {
    return ContainerNaming.containerName("ilo-" + slug(projectDir), fingerprint(options, projectDir));
  }

  // visible for testing
  static String slug(final String projectDir) {
    final var fileName = Paths.get(projectDir).getFileName();
    final var raw = Objects.isNull(fileName) ? projectDir : fileName.toString();
    // Lower-case, collapse every run of disallowed characters to a single '-', then strip leading
    // and trailing dashes. The strip is a plain linear scan rather than a regex, so it cannot
    // backtrack — a directory name can be arbitrarily long, and an anchored '-+' alternation is
    // exactly the shape static analysers flag as a potential denial-of-service.
    final var collapsed = raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_.-]+", "-");
    final var cleaned = trimDashes(collapsed);
    return cleaned.isBlank() ? "project" : cleaned;
  }

  private static String trimDashes(final String value) {
    var start = 0;
    var end = value.length();
    while (start < end && '-' == value.charAt(start)) {
      start++;
    }
    while (end > start && '-' == value.charAt(end - 1)) {
      end--;
    }
    return value.substring(start, end);
  }

  // visible for testing
  static String fingerprint(final ShellOptions options, final String projectDir) {
    // The container is created from values run through host-shell expansion, so identity is computed
    // over the same expanded strings: a value whose expansion changes (e.g. '${HOME}/cache' after HOME
    // changes) yields a different name and a fresh container, rather than silently reusing a stale one
    // built from a different definition. Only the fields the create/build commands actually expand are
    // expanded here; workingDir, remoteUser and the booleans are used raw there too.
    final var expand = OSSupport.expander();
    final var containerfile = expand.expand(options.containerfile);
    final var parts = new ArrayList<String>();
    parts.add(projectDir);
    parts.add(Objects.toString(expand.expand(options.image), ""));
    parts.add(Objects.toString(containerfile, ""));
    parts.add(Objects.toString(expand.expand(options.context), ""));
    parts.add(Objects.toString(options.workingDir, ""));
    parts.add(Objects.toString(expand.expand(options.hostname), ""));
    parts.add(Boolean.toString(options.mountProjectDir));
    parts.add(Objects.toString(expand.expand(options.workspaceMount), ""));
    // The override changes the created container's entrypoint/command, so toggling it must recreate.
    parts.add(Boolean.toString(options.overrideCommand));
    parts.add(Objects.toString(options.userMapping, ""));
    parts.add(Objects.toString(options.remoteUser, ""));
    parts.addAll(expand.expand(options.runtimeOptions));
    parts.addAll(expand.expand(options.runtimeBuildOptions));
    parts.addAll(expand.expand(options.runtimeRunOptions));
    // The volumes actually mounted, not the ones requested: --missing-volumes WARN drops a volume whose
    // host directory is missing, and once that directory exists the container must be recreated with it.
    final var missingVolumes = Objects.requireNonNullElse(options.missingVolumes, ShellVolumeBehavior.CREATE);
    parts.addAll(missingVolumes.mountedVolumes(expand.expand(options.volumes)));
    parts.addAll(expand.expand(options.variables));
    parts.addAll(expand.expand(options.ports));
    parts.add(containerfileContent(containerfile));
    parts.add(Objects.toString(options.identitySource(), ""));
    return String.join(SEPARATOR, parts);
  }

  // The Containerfile's contents are part of the identity so editing it produces a new container. It
  // is read best-effort: an unreadable path simply contributes nothing beyond the path string above.
  private static String containerfileContent(final String containerfile) {
    if (Strings.isBlank(containerfile)) {
      return "";
    }
    try {
      return Files.readString(Paths.get(containerfile));
    } catch (final IOException | RuntimeException _) {
      return "";
    }
  }

  private ShellContainer() {
    // utility class
  }

}
