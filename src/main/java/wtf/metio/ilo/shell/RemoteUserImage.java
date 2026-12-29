/*
 * SPDX-FileCopyrightText: The ilo Authors
 * SPDX-License-Identifier: 0BSD
 */
package wtf.metio.ilo.shell;

import wtf.metio.ilo.errors.RuntimeIOException;
import wtf.metio.ilo.utils.Strings;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystemException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * Builds the derived image that aligns a non-root container user's UID/GID with the host's, the way
 * the official {@code @devcontainers/cli} does for rootful Docker (which has no user namespace to map
 * through). The container then runs as that user, keeping its name, home, and passwd entry, while the
 * files it writes into the mounted project land owned by the host user.
 */
final class RemoteUserImage {

  // Run as a single line so the generated Containerfile needs no line-continuation escaping. The user
  // is changed in place: '-o' tolerates a UID/GID already taken by another account, and a missing user
  // or a base image without usermod/groupmod (e.g. busybox) is reported and skipped rather than failing
  // the build, so the worst case is unchanged ownership rather than an unusable image.
  private static final String REMAP =
      "if id %USER% >/dev/null 2>&1; then "
          + "if command -v usermod >/dev/null 2>&1 && command -v groupmod >/dev/null 2>&1; then "
          + "groupmod -o -g %NEW_GID% \"$(id -gn %USER%)\" || true; "
          + "usermod -o -u %NEW_UID% -g %NEW_GID% %USER%; "
          + "chown -R %NEW_UID%:%NEW_GID% \"$(getent passwd %USER% | cut -d: -f6)\" || true; "
          + "else echo \"ilo: usermod/groupmod unavailable; skipping UID/GID remap for %USER%\"; fi; "
          + "else echo \"ilo: user %USER% not found; skipping UID/GID remap\"; fi";

  // POSIX permissions and owners do not exist on every file system (e.g. Windows), where the cache
  // directory already sits in the user's own profile.
  private static final boolean POSIX = FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
  private static final FileAttribute<?>[] OWNER_ONLY_DIRECTORY = ownerOnly("rwx------");
  private static final FileAttribute<?>[] OWNER_ONLY_FILE = ownerOnly("rw-------");

  /**
   * Extracts the user name from a {@code {{.Config.User}}} image-inspect result. A {@code user:group}
   * spec keeps only the user; an empty result (the image declares no user, i.e. root) yields null.
   *
   * @param inspectOutput The captured inspect output.
   * @return The configured user name, or null when none is set.
   */
  static String imageUser(final String inspectOutput) {
    final var trimmed = inspectOutput == null ? "" : inspectOutput.strip();
    if (trimmed.isEmpty()) {
      return null;
    }
    final var name = trimmed.split(":", 2)[0];
    return name.isBlank() ? null : name;
  }

  /**
   * Extracts a numeric id from the output of {@code id <user>}, e.g. {@code uid=1000(node) gid=1000(node)}.
   *
   * @param idOutput The captured {@code id} output.
   * @param field    The field to read, {@code uid} or {@code gid}.
   * @return The numeric id, or null when the field is absent.
   */
  static String userId(final String idOutput, final String field) {
    if (idOutput == null) {
      return null;
    }
    final var matcher = Pattern.compile(field + "=(\\d+)").matcher(idOutput);
    return matcher.find() ? matcher.group(1) : null;
  }

  /**
   * Generates the derived Containerfile: layered straight onto a base image, or appended to an
   * existing Containerfile so the user's own build runs first.
   *
   * @param fromImage          The base image to build from, or null when building on a Containerfile.
   * @param baseContainerfile  The existing Containerfile's contents, or null when building on an image.
   * @param remoteUser         The user to remap and run as.
   * @param hostUid            The host UID to give the user.
   * @param hostGid            The host GID to give the user.
   * @return The generated Containerfile contents.
   */
  static String containerfile(final String fromImage, final String baseContainerfile,
      final String remoteUser, final String hostUid, final String hostGid) {
    final var base = fromImage != null ? "FROM " + fromImage : baseContainerfile;
    final var run = REMAP
        .replace("%USER%", remoteUser)
        .replace("%NEW_UID%", hostUid)
        .replace("%NEW_GID%", hostGid);
    return base + "\nUSER root\nRUN " + run + "\nUSER " + remoteUser + "\n";
  }

  /**
   * A repository tag derived from the generated contents, so an unchanged definition reuses the same
   * image (and container) while any change to the base, user, or host IDs produces a new one.
   *
   * @param content The generated Containerfile contents.
   * @return The derived image tag.
   */
  static String tag(final String content) {
    return "ilo-remote-user:" + hash(content);
  }

  /**
   * Generates the derived Containerfile for the given options and repoints them at it: the build runs
   * the generated file, tags the result deterministically, and (for an image-based environment, which
   * has no build context of its own) builds from the generated file's directory.
   *
   * @param options       The options to rewrite in place.
   * @param image         The expanded base image, used when no Containerfile is given.
   * @param containerfile The expanded Containerfile path, or blank to derive from the image.
   * @param hostUid       The host UID to give the user.
   * @param hostGid       The host GID to give the user.
   */
  static void rewrite(final ShellOptions options, final String image, final String containerfile,
      final String hostUid, final String hostGid) {
    final var onImage = Strings.isBlank(containerfile);
    final var content = containerfile(
        onImage ? image : null,
        onImage ? null : read(containerfile),
        options.remoteUser, hostUid, hostGid);
    final var file = write(content);
    options.image = tag(content);
    options.containerfile = file.toString();
    if (Strings.isBlank(options.context)) {
      options.context = file.getParent().toString();
    }
  }

  // Written to a deterministic path so the same definition yields the same file across runs, keeping
  // the container fingerprint (which includes the Containerfile path and contents) stable for reuse.
  // The directory is private to the user, so nobody else can plant or swap the file between this write
  // and the build that reads it. The content goes to a temp file that is renamed into place, because a
  // rename replaces whatever holds the name while a direct write would follow a symlink there.
  private static Path write(final String content) {
    final var directory = directory();
    try {
      Files.createDirectories(directory, OWNER_ONLY_DIRECTORY);
      final var temp = Files.createTempFile(directory, "remote-user-", ".tmp", OWNER_ONLY_FILE);
      try {
        if (POSIX) {
          // The owner of a file this process just created is the current user, whatever user.name says.
          requirePrivate(directory, Files.getOwner(temp, LinkOption.NOFOLLOW_LINKS));
        }
        Files.writeString(temp, content);
        final var file = directory.resolve("remote-user-" + hash(content) + ".containerfile");
        move(temp, file);
        return file;
      } catch (final IOException exception) {
        Files.deleteIfExists(temp);
        throw exception;
      }
    } catch (final IOException exception) {
      throw new RuntimeIOException(exception);
    }
  }

  /**
   * The directory holding the generated Containerfiles. It doubles as the build context of an
   * image-based environment, so nothing else may be stored in it.
   *
   * @return The per-user cache directory, which may not exist yet.
   */
  // visible for testing
  static Path directory() {
    final var xdgCacheHome = System.getenv("XDG_CACHE_HOME");
    final var base = Strings.isNotBlank(xdgCacheHome)
        ? Paths.get(xdgCacheHome)
        : Paths.get(System.getProperty("user.home"), ".cache");
    return base.resolve("ilo").resolve("remote-user");
  }

  /**
   * Refuses a directory in which another user could create, replace or redirect files.
   *
   * @param directory The directory to check, without following a symlink in its place.
   * @param self      The current user.
   * @throws IOException When the directory is not private to the current user or cannot be read.
   */
  // visible for testing
  static void requirePrivate(final Path directory, final UserPrincipal self) throws IOException {
    final var attributes = Files.readAttributes(directory, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    if (attributes.isSymbolicLink()) {
      throw refusal(directory, "is a symbolic link");
    }
    if (!attributes.isDirectory()) {
      throw refusal(directory, "is not a directory");
    }
    if (!attributes.owner().equals(self)) {
      throw refusal(directory, "is not owned by you");
    }
    final var permissions = attributes.permissions();
    if (permissions.contains(PosixFilePermission.GROUP_WRITE)
        || permissions.contains(PosixFilePermission.OTHERS_WRITE)) {
      throw refusal(directory, "is writable by other users");
    }
  }

  private static FileSystemException refusal(final Path directory, final String reason) {
    return new FileSystemException(directory.toString(), null, reason);
  }

  // Atomic where the file system supports it; otherwise a plain replace, which still never writes
  // through an existing file or symlink.
  private static void move(final Path temp, final Path file) throws IOException {
    try {
      Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } catch (final AtomicMoveNotSupportedException _) {
      Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
    }
  }

  private static FileAttribute<?>[] ownerOnly(final String permissions) {
    return POSIX
        ? new FileAttribute<?>[]{PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(permissions))}
        : new FileAttribute<?>[0];
  }

  private static String read(final String containerfile) {
    try {
      return Files.readString(Paths.get(containerfile));
    } catch (final IOException exception) {
      throw new RuntimeIOException(exception);
    }
  }

  // A SHA-256 digest (truncated) rather than String.hashCode, so two different generated files cannot
  // collide onto the same tag/path and silently reuse each other's derived image.
  private static String hash(final String content) {
    try {
      final var digest = MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest).substring(0, 16);
    } catch (final NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is required to be present on every JVM", exception);
    }
  }

  private RemoteUserImage() {
    // utility class
  }

}
