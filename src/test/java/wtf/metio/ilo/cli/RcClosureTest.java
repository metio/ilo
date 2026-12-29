/*
 * SPDX-FileCopyrightText: The ilo Authors
 * SPDX-License-Identifier: 0BSD
 */
package wtf.metio.ilo.cli;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import wtf.metio.ilo.errors.RuntimeIOException;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("RcClosure")
class RcClosureTest {

  @TempDir
  Path directory;

  @Test
  @DisplayName("fingerprints a file without references by its content alone")
  void fingerprintsPlainContent() throws IOException, NoSuchAlgorithmException {
    final var rc = write(".ilo.rc", "shell\nfedora:latest\n");
    final var expected = HexFormat.of().formatHex(
        MessageDigest.getInstance("SHA-256").digest("shell\nfedora:latest\n".getBytes()));
    final var closure = RcClosure.of(rc);

    assertEquals(expected, closure.fingerprint());
    assertEquals(rc, closure.root());
    assertTrue(closure.references().isEmpty());
    assertTrue(closure.refusal().isEmpty());

    final var store = write("trusted-rc", expected + "\t" + rc.toAbsolutePath().normalize() + "\n");
    assertTrue(RcTrust.isTrusted(store, rc), "an entry holding the plain content hash stays valid");
  }

  @ParameterizedTest
  @DisplayName("recognizes a reference")
  @ValueSource(strings = {"@x", "'@x'", "\"@x\"", "  @x", "shell @x", "@x # comment", "@x\r\nshell"})
  void recognizesReference(final String content) throws IOException {
    assertTrue(referencedFiles(write(".ilo.rc", content)).contains(new File("x").getAbsoluteFile()));
  }

  @ParameterizedTest
  @DisplayName("ignores tokens that picocli does not expand")
  @ValueSource(strings = {"'q @x'", "--o=@x", "# @x", "  # @x", "@@x", "@", "x", ""})
  void ignoresOtherTokens(final String content) throws IOException {
    assertEquals(List.of(), RcClosure.of(write(".ilo.rc", content)).references());
  }

  @Test
  @DisplayName("follows both the token and the whole line")
  void followsBothTokenizations() throws IOException {
    assertEquals(
        List.of(new File("x").getAbsoluteFile(), new File("x y").getAbsoluteFile()),
        referencedFiles(write(".ilo.rc", "@x y\n")));
  }

  @Test
  @DisplayName("reports missing files and directories")
  void reportsStates() throws IOException {
    final var file = write("file", "shell\n");
    final var missing = directory.resolve("missing");
    final var folder = Files.createDirectory(directory.resolve("folder"));
    final var closure = RcClosure.of(write(".ilo.rc", reference(file) + reference(missing) + reference(folder)));

    assertEquals(List.of(
        new RcClosure.Reference(file.toFile(), RcClosure.State.FILE),
        new RcClosure.Reference(missing.toFile(), RcClosure.State.UNREADABLE),
        new RcClosure.Reference(folder.toFile(), RcClosure.State.DIRECTORY)), closure.references());
    assertTrue(closure.refusal().isEmpty());
  }

  @Test
  @EnabledOnOs({OS.LINUX, OS.MAC})
  @DisplayName("refuses a reference to a device")
  void refusesDevice() throws IOException {
    final var closure = RcClosure.of(write(".ilo.rc", "@/dev/null\n@y\n"));

    assertEquals(
        List.of(new RcClosure.Reference(new File("/dev/null"), RcClosure.State.SPECIAL)), closure.references());
    assertEquals("it references /dev/null, which is neither a regular file nor a directory",
        closure.refusal().orElseThrow());
    assertThrows(IllegalStateException.class, closure::fingerprint);
  }

  @Test
  @DisplayName("refuses a nested reference whose path holds a control character")
  void refusesControlCharacterInReference() throws IOException {
    // The tokenizer turns the octal escape inside the quotes into the escape character.
    final var nested = write("nested", "'@a\\033b'\n");
    final var closure = RcClosure.of(write(".ilo.rc", reference(nested) + "@y\n"));

    assertEquals(List.of(nested.toFile()), closure.references().stream().map(RcClosure.Reference::file).toList());
    final var refusal = closure.refusal().orElseThrow();
    assertTrue(refusal.contains("a\\u001bb, whose path contains a control character"), refusal);
  }

  @Test
  @EnabledOnOs({OS.LINUX, OS.MAC})
  @DisplayName("refuses a run command file whose path holds a control character without reading it")
  void refusesControlCharacterInRoot() {
    final var closure = RcClosure.of(directory.resolve("a\nb"));

    assertEquals("its path contains a control character", closure.refusal().orElseThrow());
    assertThrows(IllegalStateException.class, closure::fingerprint);
  }

  @Test
  @DisplayName("fails for a run command file that cannot be read")
  void failsForMissingRoot() {
    final var missing = directory.resolve("missing");
    assertThrows(RuntimeIOException.class, () -> RcClosure.of(missing));
  }

  @Test
  @DisplayName("terminates on a cycle")
  void terminatesOnCycle() throws IOException {
    final var a = directory.resolve("a");
    final var b = write("b", reference(a));
    write("a", reference(b));

    assertEquals(List.of(b.toFile()), referencedFiles(a));
  }

  @Test
  @DisplayName("records a file shared by two references once and in depth-first order")
  void recordsSharedFileOnce() throws IOException {
    final var shared = write("shared", "shell\n");
    final var left = write("left", reference(shared));
    final var right = write("right", reference(shared));
    final var rc = write(".ilo.rc", reference(left) + reference(right));

    assertEquals(List.of(left.toFile(), shared.toFile(), right.toFile()), referencedFiles(rc));
  }

  @Test
  @DisplayName("fingerprint covers files referenced by references")
  void fingerprintCoversNestedFiles() throws IOException {
    final var c = write("c", "one\n");
    final var b = write("b", reference(c));
    final var a = write("a", reference(b));
    final var before = RcClosure.of(a).fingerprint();

    assertEquals(before, RcClosure.of(a).fingerprint(), "unchanged files keep their fingerprint");
    write("c", "two\n");
    assertNotEquals(before, RcClosure.of(a).fingerprint());
  }

  @Test
  @DisplayName("fingerprint covers the content of a run command file that references others")
  void fingerprintCoversRootContent() throws IOException {
    final var reference = reference(write("file", "shell\n"));
    final var before = RcClosure.of(write(".ilo.rc", reference)).fingerprint();

    assertNotEquals(before, RcClosure.of(write(".ilo.rc", reference + "--hostname=$(touch x)\n")).fingerprint());
  }

  @Test
  @DisplayName("fingerprint covers the state of a reference")
  void fingerprintCoversState() throws IOException {
    final var target = directory.resolve("target");
    final var rc = write(".ilo.rc", reference(target));
    final var missing = RcClosure.of(rc).fingerprint();
    Files.writeString(target, "");
    final var file = RcClosure.of(rc).fingerprint();
    Files.delete(target);
    Files.createDirectory(target);
    final var folder = RcClosure.of(rc).fingerprint();

    assertNotEquals(missing, file);
    assertNotEquals(file, folder);
    assertNotEquals(missing, folder);
  }

  @Test
  @DisplayName("escapes control characters only")
  void escapesControlCharacters() {
    assertEquals("a\\u0000\\u000a\\u001b\\u007f\\u0085 b/\u00e4\u20ac",
        RcClosure.printable("a\0\n\u001b\u007f\u0085 b/\u00e4\u20ac"));
  }

  @Test
  @DisplayName("detects control characters")
  void detectsControlCharacters() {
    assertAll(
        () -> assertFalse(RcClosure.hasControlCharacter("/home/\u00e4 user/.ilo.rc")),
        () -> assertTrue(RcClosure.hasControlCharacter("a\tb")),
        () -> assertTrue(RcClosure.hasControlCharacter("a\u007fb")),
        () -> assertTrue(RcClosure.hasControlCharacter("a\u009fb")));
  }

  private Path write(final String name, final String content) throws IOException {
    return Files.writeString(directory.resolve(name), content);
  }

  private static List<File> referencedFiles(final Path runCommandFile) {
    return RcClosure.of(runCommandFile).references().stream().map(RcClosure.Reference::file).toList();
  }

  // Unquoted, since the tokenizer processes backslash escapes inside quotes.
  private static String reference(final Path file) {
    return "@" + file.toAbsolutePath() + "\n";
  }

}
