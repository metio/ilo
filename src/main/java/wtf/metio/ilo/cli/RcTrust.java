/*
 * SPDX-FileCopyrightText: The ilo Authors
 * SPDX-License-Identifier: 0BSD
 */
package wtf.metio.ilo.cli;

import wtf.metio.ilo.errors.RuntimeIOException;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Persistent allowlist of trusted run command files.
 *
 * <p>A run command file is auto-discovered from the working directory and can run arbitrary commands
 * on the host when ilo expands option values (command substitution like {@code $(...)} is evaluated
 * by a host shell). A file is therefore only loaded after the user has trusted it. Trust binds the
 * file's absolute path to the fingerprint of its {@link RcClosure}, which covers every argument file it
 * pulls in. Moving the file to another path, changing its content, or changing, creating or removing a
 * file it references revokes trust and forces a fresh decision.</p>
 *
 * <p>The store holds one {@code <fingerprint>TAB<path>} entry per line. A path with a control character
 * could split its entry or forge one for another path, so such a path is never trusted or recorded.</p>
 *
 * <p>The trust check hashes the files of the closure and picocli then re-reads the same files to expand
 * them as argument files, so there is a narrow time-of-check/time-of-use window in which a local actor
 * with write access could swap the content of any of them between the two reads. The window is
 * accepted: exploiting it requires the ability to write such a file at exactly that instant, and an
 * actor with that access could simply have changed the file before the run — trust is a guard against
 * unfamiliar project files, not against a local attacker who already controls them.</p>
 *
 * <p>Trusting is a read-modify-write under no cross-process lock, so two ilo runs trusting different
 * files at the same instant can lose one update. The atomic move keeps the store from ever being
 * half-written; a lost entry is benign — that file is simply re-prompted on its next run (trust fails
 * closed), so the store self-heals rather than granting anything it should not.</p>
 */
public final class RcTrust {

  private RcTrust() {
    // utility class
  }

  /**
   * Records the given run command file as trusted in the user's trust store.
   *
   * @param runCommandFile The file to trust.
   */
  public static void trust(final Path runCommandFile) {
    trust(trustStore(), runCommandFile);
  }

  // visible for testing
  static boolean isTrusted(final Path store, final Path runCommandFile) {
    return isTrusted(store, RcClosure.of(runCommandFile));
  }

  static boolean isTrusted(final Path store, final RcClosure closure) {
    if (closure.refusal().isPresent()) {
      return false;
    }
    final var expected = Entry.of(closure);
    return readStore(store).stream().map(Entry::parse).flatMap(Optional::stream).anyMatch(expected::equals);
  }

  /**
   * Reports whether the store already trusts the given path at <em>some</em> content. When this is
   * true but {@link #isTrusted} is false, the file or one it references has changed since it was trusted.
   *
   * @param store          The trust store to read.
   * @param runCommandFile The file to look up.
   * @return Whether any entry for this file's path exists, regardless of its content.
   */
  // visible for testing
  static boolean knowsPath(final Path store, final Path runCommandFile) {
    final var path = absolute(runCommandFile);
    return readStore(store).stream().anyMatch(line -> hasPath(line, path));
  }

  // visible for testing
  static void trust(final Path store, final Path runCommandFile) {
    trust(store, RcClosure.of(runCommandFile));
  }

  static void trust(final Path store, final RcClosure closure) {
    if (closure.refusal().isPresent() || isTrusted(store, closure)) {
      return;
    }
    // Replace any stale entry for the same path so a re-trusted file keeps a single, current entry.
    final var entry = Entry.of(closure);
    final var entries = new ArrayList<>(readStore(store));
    entries.removeIf(line -> hasPath(line, entry.path()));
    entries.add(entry.line());
    try {
      final var parent = store.toAbsolutePath().getParent();
      Files.createDirectories(parent);
      // Write to a sibling temp file and move it into place, so a crash or a concurrent writer can
      // never leave the trust store half-written (which would silently drop trusted entries).
      final var temp = Files.createTempFile(parent, "trusted-rc", ".tmp");
      try {
        Files.write(temp, entries);
        move(temp, store);
      } catch (final IOException exception) {
        Files.deleteIfExists(temp);
        throw exception;
      }
    } catch (final IOException exception) {
      throw new RuntimeIOException(exception);
    }
  }

  // Atomic where the filesystem supports it; otherwise a plain replace, which is still a single rename
  // rather than an in-place truncate-and-write.
  private static void move(final Path temp, final Path store) throws IOException {
    try {
      Files.move(temp, store, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } catch (final AtomicMoveNotSupportedException _) {
      Files.move(temp, store, StandardCopyOption.REPLACE_EXISTING);
    }
  }

  private static List<String> readStore(final Path store) {
    if (!Files.isReadable(store)) {
      return List.of();
    }
    try {
      return Files.readAllLines(store);
    } catch (final IOException exception) {
      throw new RuntimeIOException(exception);
    }
  }

  private static boolean hasPath(final String line, final String path) {
    return Entry.parse(line).filter(entry -> entry.path().equals(path)).isPresent();
  }

  private static String absolute(final Path runCommandFile) {
    return runCommandFile.toAbsolutePath().normalize().toString();
  }

  // visible for testing
  static String entry(final Path runCommandFile) {
    return Entry.of(RcClosure.of(runCommandFile)).line();
  }

  // visible for testing
  static String fingerprint(final Path runCommandFile) {
    return RcClosure.of(runCommandFile).fingerprint();
  }

  // visible for testing
  static Path trustStore() {
    final var override = System.getenv(EnvironmentVariables.ILO_TRUST_FILE.name());
    if (null != override && !override.isBlank()) {
      return Paths.get(override);
    }
    final var xdgConfigHome = System.getenv("XDG_CONFIG_HOME");
    final var base = null != xdgConfigHome && !xdgConfigHome.isBlank()
        ? Paths.get(xdgConfigHome)
        : Paths.get(System.getProperty("user.home"), ".config");
    return base.resolve("ilo").resolve("trusted-rc");
  }

  private record Entry(String fingerprint, String path) {

    private static Entry of(final RcClosure closure) {
      return new Entry(closure.fingerprint(), absolute(closure.root()));
    }

    // A line without a separator is no entry.
    private static Optional<Entry> parse(final String line) {
      final var separator = line.indexOf('\t');
      return 0 > separator
          ? Optional.empty()
          : Optional.of(new Entry(line.substring(0, separator), line.substring(separator + 1)));
    }

    private String line() {
      return fingerprint + "\t" + path;
    }
  }

}
