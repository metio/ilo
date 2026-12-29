/*
 * SPDX-FileCopyrightText: The ilo Authors
 * SPDX-License-Identifier: 0BSD
 */
package wtf.metio.ilo.cli;

import wtf.metio.ilo.errors.RuntimeIOException;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.LineNumberReader;
import java.io.StreamTokenizer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * A run command file together with every argument file it pulls in, directly or through another one.
 *
 * <p>Picocli expands {@code @file} tokens inside an argument file recursively, so the content of a run
 * command file alone does not determine which arguments it contributes. The walk mirrors picocli's
 * expansion rules: names resolve against the process working directory, names are opened without being
 * normalized, and a file that was visited already is not expanded again. Where picocli's two
 * tokenizers disagree the walk follows both, because an additional reference only makes trust
 * stricter while a missed one would let a file change unnoticed.</p>
 */
final class RcClosure {

  /** What a reference led to when the closure was walked. */
  enum State {
    /** A regular file whose content is part of the fingerprint. */
    FILE,
    /** A missing or unreadable file, whose reference picocli passes on as a literal argument. */
    UNREADABLE,
    /** A directory, which picocli fails to expand. */
    DIRECTORY,
    /** A device, pipe or socket, whose content cannot be bound to a fingerprint. */
    SPECIAL
  }

  /**
   * An argument file named by the run command file or by another reference.
   *
   * @param file  The absolute file, not normalized. A {@link File} holds names that a {@link Path}
   *              rejects on Windows and that picocli treats as missing files.
   * @param state What the reference led to.
   */
  record Reference(File file, State state) {
  }

  // Keeps the fingerprint of a closure from ever equalling the plain content hash of a single file.
  private static final String DOMAIN = "ilo-rc-closure-v1\0";

  private final Path root;
  private final List<Reference> references = new ArrayList<>();
  private final Set<String> visited = new HashSet<>();
  private final StringBuilder records = new StringBuilder(DOMAIN);
  private String rootDigest = "";
  private String refusal;

  private RcClosure(final Path root) {
    this.root = root;
  }

  /**
   * Walks the argument files the given run command file pulls in.
   *
   * @param runCommandFile The run command file to start from.
   * @return The closure of the file.
   */
  static RcClosure of(final Path runCommandFile) {
    final var closure = new RcClosure(runCommandFile);
    final var file = runCommandFile.toAbsolutePath().toFile();
    if (hasControlCharacter(file.getPath())) {
      closure.refusal = "its path contains a control character";
      return closure;
    }
    closure.visited.add(file.getPath());
    final var content = read(file);
    closure.rootDigest = sha256(content);
    closure.addRecord(file, State.FILE, closure.rootDigest);
    closure.followAll(content);
    return closure;
  }

  Path root() {
    return root;
  }

  /**
   * @return The referenced files without the run command file itself, each once, in the order in which
   * a depth-first walk first meets them.
   */
  List<Reference> references() {
    return List.copyOf(references);
  }

  /**
   * @return Why the run command file must not be loaded, safe to print on a terminal. The walk stops
   * at the first reason, so a refused closure is incomplete and has no fingerprint.
   */
  Optional<String> refusal() {
    return Optional.ofNullable(refusal);
  }

  /**
   * @return The hash of the run command file's content when it references no other file, otherwise a
   * hash over the path, state and content of every file in the closure.
   */
  String fingerprint() {
    if (null != refusal) {
      throw new IllegalStateException("A refused run command file has no fingerprint");
    }
    return references.isEmpty() ? rootDigest : sha256(records.toString().getBytes(StandardCharsets.UTF_8));
  }

  static boolean hasControlCharacter(final String text) {
    return text.chars().anyMatch(Character::isISOControl);
  }

  /**
   * Renders control characters as unicode escapes, so that printing the text cannot steer the terminal.
   *
   * @param text The text to render.
   * @return The text without any control character.
   */
  static String printable(final String text) {
    final var result = new StringBuilder(text.length());
    text.chars().forEach(character -> {
      if (Character.isISOControl(character)) {
        result.append(String.format("\\u%04x", character));
      } else {
        result.append((char) character);
      }
    });
    return result.toString();
  }

  private void followAll(final byte[] content) {
    for (final var name : referencedNames(content)) {
      follow(new File(name));
      if (null != refusal) {
        return;
      }
    }
  }

  private void follow(final File file) {
    final var path = file.getAbsolutePath();
    if (hasControlCharacter(path)) {
      refusal = "it references " + printable(path) + ", whose path contains a control character";
      return;
    }
    if (!visited.add(path)) {
      return;
    }
    final var state = stateOf(file);
    references.add(new Reference(file.getAbsoluteFile(), state));
    if (State.SPECIAL == state) {
      refusal = "it references " + path + ", which is neither a regular file nor a directory";
    } else if (State.FILE == state) {
      final var content = read(file);
      addRecord(file, state, sha256(content));
      followAll(content);
    } else {
      addRecord(file, state, "");
    }
  }

  private void addRecord(final File file, final State state, final String digest) {
    final var name = switch (state) {
      case FILE -> "file";
      case UNREADABLE -> "unreadable";
      case DIRECTORY -> "directory";
      case SPECIAL -> "special";
    };
    records.append(file.getAbsolutePath()).append('\0').append(name).append('\0').append(digest).append('\n');
  }

  private static State stateOf(final File file) {
    if (!file.canRead()) {
      return State.UNREADABLE;
    }
    if (file.isDirectory()) {
      return State.DIRECTORY;
    }
    return file.isFile() ? State.FILE : State.SPECIAL;
  }

  private static Set<String> referencedNames(final byte[] content) {
    final var names = new LinkedHashSet<String>();
    try {
      final var tokenizer = tokenizer(content);
      while (StreamTokenizer.TT_EOF != tokenizer.nextToken()) {
        addReferencedName(tokenizer.sval, names);
      }
    } catch (final IOException exception) {
      throw new RuntimeIOException(exception);
    }
    // With the system property 'picocli.useSimplifiedAtFiles' picocli takes a whole line as one token.
    // A comment line starts with '#' and therefore never names a reference.
    reader(content).lines().forEach(line -> addReferencedName(line, names));
    return names;
  }

  // '@@name' is picocli's escape for the literal argument '@name', and a lone '@' is an argument too.
  private static void addReferencedName(final String token, final Set<? super String> names) {
    if (1 < token.length() && token.startsWith("@") && !token.startsWith("@@")) {
      names.add(token.substring(1));
    }
  }

  // Configured like the tokenizer in picocli's CommandLine.Interpreter.expandValidArgumentFile.
  private static StreamTokenizer tokenizer(final byte[] content) {
    final var tokenizer = new StreamTokenizer(reader(content));
    tokenizer.resetSyntax();
    tokenizer.wordChars(' ', 255);
    tokenizer.whitespaceChars(0, ' ');
    tokenizer.quoteChar('"');
    tokenizer.quoteChar('\'');
    tokenizer.commentChar('#');
    return tokenizer;
  }

  private static LineNumberReader reader(final byte[] content) {
    return new LineNumberReader(
        new InputStreamReader(new ByteArrayInputStream(content), Charset.defaultCharset()));
  }

  private static byte[] read(final File file) {
    try {
      return Files.readAllBytes(file.toPath());
    } catch (final IOException exception) {
      throw new RuntimeIOException(exception);
    }
  }

  private static String sha256(final byte[] content) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    } catch (final NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is required to be present on every JVM", exception);
    }
  }

}
