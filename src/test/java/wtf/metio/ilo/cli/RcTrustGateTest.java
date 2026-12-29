/*
 * SPDX-FileCopyrightText: The ilo Authors
 * SPDX-License-Identifier: 0BSD
 */
package wtf.metio.ilo.cli;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import uk.org.webcompere.systemstubs.jupiter.SystemStubsExtension;
import uk.org.webcompere.systemstubs.stream.SystemErr;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("RcTrustGate")
@ExtendWith(SystemStubsExtension.class)
class RcTrustGateTest {

  @ParameterizedTest
  @DisplayName("grants trust for an affirmative answer")
  @ValueSource(strings = {"y", "Y", "yes", "YES", " yes ", "a", "always", "ALWAYS"})
  void grantsForAffirmativeAnswer(final String answer) {
    assertTrue(RcTrustGate.grants(answer));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "n", "no", "nope", "later", "yeah"})
  @DisplayName("denies trust for anything else")
  void deniesForOtherAnswer(final String answer) {
    assertFalse(RcTrustGate.grants(answer));
  }

  @Test
  @DisplayName("loads an already trusted file without prompting")
  void loadsTrustedFileWithoutPrompting(@TempDir final Path directory) throws IOException {
    final var rc = Files.writeString(directory.resolve(".ilo.rc"), "shell\n");
    final var store = directory.resolve("trusted-rc");
    RcTrust.trust(store, rc);
    final RcTrustGate.TrustPrompt failIfAsked =
        (path, changed) -> fail("prompt must not be invoked for a trusted file");

    assertTrue(new RcTrustGate(store, failIfAsked).test(rc));
  }

  @Test
  @DisplayName("remembers and loads an untrusted file once trust is granted")
  void remembersWhenGranted(@TempDir final Path directory) throws IOException {
    final var rc = Files.writeString(directory.resolve(".ilo.rc"), "shell\n");
    final var store = directory.resolve("trusted-rc");

    assertTrue(new RcTrustGate(store, (path, changed) -> true).test(rc));
    assertTrue(RcTrust.isTrusted(store, rc), "file should now be remembered");
  }

  @Test
  @DisplayName("skips and does not remember an untrusted file when trust is denied")
  void skipsWhenDenied(@TempDir final Path directory, final SystemErr systemErr) throws IOException {
    final var rc = Files.writeString(directory.resolve(".ilo.rc"), "shell\n");
    final var store = directory.resolve("trusted-rc");

    assertFalse(new RcTrustGate(store, (path, changed) -> false).test(rc));
    assertFalse(RcTrust.isTrusted(store, rc), "file must not be remembered when denied");
    assertTrue(systemErr.getText().contains("untrusted run command file"));
  }

  @Test
  @DisplayName("tells a brand-new file apart from a changed one when prompting")
  void reportsContentChangeToPrompt(@TempDir final Path directory) throws IOException {
    final var rc = Files.writeString(directory.resolve(".ilo.rc"), "shell\n");
    final var store = directory.resolve("trusted-rc");
    final var changedFlags = new java.util.ArrayList<Boolean>();
    final RcTrustGate.TrustPrompt prompt = (path, changed) -> {
      changedFlags.add(changed);
      return true;
    };

    new RcTrustGate(store, prompt).test(rc);          // first encounter: brand new
    Files.writeString(rc, "shell\n--volume\n$(evil)\n");
    new RcTrustGate(store, prompt).test(rc);          // same path, different content

    assertEquals(java.util.List.of(false, true), changedFlags);
  }

  @Test
  @DisplayName("notice for a new file explains it is untrusted")
  void noticeForNewFile(@TempDir final Path directory) throws IOException {
    final var rc = Files.writeString(directory.resolve(".ilo.rc"), "shell\n");
    final var notice = RcTrustGate.notice(RcClosure.of(rc), false);
    assertTrue(notice.contains("untrusted run command file"), notice);
    assertFalse(notice.contains("has changed"), notice);
  }

  @Test
  @DisplayName("notice for a changed file explains the re-trust")
  void noticeForChangedFile(@TempDir final Path directory) throws IOException {
    final var rc = Files.writeString(directory.resolve(".ilo.rc"), "shell\n");
    final var notice = RcTrustGate.notice(RcClosure.of(rc), true);
    assertTrue(notice.contains("has changed since you trusted it"), notice);
  }

  @Test
  @DisplayName("notice names the referenced argument files")
  void noticeNamesReferences(@TempDir final Path directory) throws IOException {
    final var file = Files.writeString(directory.resolve("file"), "shell\n").toAbsolutePath();
    final var missing = directory.resolve("missing").toAbsolutePath();
    final var folder = Files.createDirectory(directory.resolve("folder")).toAbsolutePath();
    final var rc = Files.writeString(directory.resolve(".ilo.rc"),
        "@" + file + "\n@" + missing + "\n@" + folder + "\n");

    assertEquals(List.of(
        "ilo found an untrusted run command file: " + rc.toAbsolutePath(),
        "Loading it lets it run arbitrary commands on your machine.",
        "It also loads these argument files, and trusting covers them too:",
        "  " + file,
        "  " + missing + " (missing)",
        "  " + folder + " (directory)"), RcTrustGate.notice(RcClosure.of(rc), false).lines().toList());
  }

  @Test
  @DisplayName("notice for a file without references has two lines")
  void noticeWithoutReferences(@TempDir final Path directory) throws IOException {
    final var rc = Files.writeString(directory.resolve(".ilo.rc"), "shell\n");

    assertEquals(List.of(
        "ilo: the run command file " + rc.toAbsolutePath() + " has changed since you trusted it.",
        "Re-trusting it lets the new content run arbitrary commands on your machine."),
        RcTrustGate.notice(RcClosure.of(rc), true).lines().toList());
  }

  @Test
  @DisplayName("refuses an untrusted file in a non-interactive session")
  void refusesWithoutTerminal(@TempDir final Path directory, final SystemErr systemErr) throws IOException {
    // Surefire forks with redirected streams, so no real terminal is attached. Asserting this first
    // guarantees askOnConsole takes the non-interactive branch and never blocks on a prompt.
    assertFalse(Terminal.isInteractive(), "test JVM must not be treated as interactive");
    final var rc = Files.writeString(directory.resolve(".ilo.rc"), "shell\n");

    assertFalse(RcTrustGate.askOnConsole(RcClosure.of(rc), false));
    assertTrue(systemErr.getText().contains("non-interactive"));
  }

  @Test
  @DisplayName("prompts again when a referenced argument file changes")
  void promptsAgainWhenReferencedFileChanges(@TempDir final Path directory) throws IOException {
    final var other = Files.writeString(directory.resolve("other"), "--hostname=a\n");
    final var rc = Files.writeString(directory.resolve(".ilo.rc"), "@" + other.toAbsolutePath() + "\n");
    final var store = directory.resolve("trusted-rc");
    final var changedFlags = new ArrayList<Boolean>();
    final RcTrustGate.TrustPrompt prompt = (_, changed) -> changedFlags.add(changed);

    assertTrue(new RcTrustGate(store, prompt).test(rc));
    Files.writeString(other, "--hostname=$(touch x)\n");
    assertTrue(new RcTrustGate(store, prompt).test(rc));

    assertEquals(List.of(false, true), changedFlags);
  }

  @Test
  @DisplayName("prompts again when a missing referenced argument file appears")
  void promptsAgainWhenMissingReferenceAppears(@TempDir final Path directory) throws IOException {
    final var missing = directory.resolve("missing").toAbsolutePath();
    final var rc = Files.writeString(directory.resolve(".ilo.rc"), "@" + missing + "\n");
    final var store = directory.resolve("trusted-rc");
    final var changedFlags = new ArrayList<Boolean>();
    final RcTrustGate.TrustPrompt prompt = (_, changed) -> changedFlags.add(changed);

    assertTrue(new RcTrustGate(store, prompt).test(rc));
    Files.writeString(missing, "--hostname=$(touch x)\n");
    assertTrue(new RcTrustGate(store, prompt).test(rc));

    assertEquals(List.of(false, true), changedFlags);
  }

  @Test
  @EnabledOnOs({OS.LINUX, OS.MAC})
  @DisplayName("refuses a path whose line feed would forge an entry for another file")
  void refusesForgedEntry(@TempDir final Path directory) throws IOException {
    final var other = Files.writeString(directory.resolve("other.rc"), "shell\n");
    final var rc = Path.of(directory.toAbsolutePath() + "/x\n" + RcTrust.entry(other));
    Files.createDirectories(rc.getParent());
    Files.writeString(rc, "shell\n");
    final var store = directory.resolve("trusted-rc");
    final var asked = new AtomicBoolean();

    final var loaded = new RcTrustGate(store, (_, _) -> {
      asked.set(true);
      return true;
    }).test(rc);

    assertAll(
        () -> assertFalse(asked.get(), "prompt must not be invoked"),
        () -> assertFalse(loaded, "file must not be loaded"),
        () -> assertFalse(RcTrust.isTrusted(store, other), "other file must not become trusted"),
        () -> assertFalse(Files.exists(store), "nothing must be stored"));
  }

  @Test
  @EnabledOnOs({OS.LINUX, OS.MAC})
  @DisplayName("prints a refused path without its control characters")
  void printsRefusedPathEscaped(@TempDir final Path directory, final SystemErr systemErr) throws IOException {
    final var parent = Files.createDirectory(directory.resolve("x\u001b[2J"));
    final var rc = Files.writeString(parent.resolve(".ilo.rc"), "shell\n");

    assertFalse(new RcTrustGate(directory.resolve("trusted-rc"), (_, _) -> true).test(rc));
    assertAll(
        () -> assertTrue(systemErr.getText().contains("ilo: refusing to load run command file "), systemErr.getText()),
        () -> assertTrue(systemErr.getText().contains("x\\u001b[2J"), systemErr.getText()),
        () -> assertFalse(systemErr.getText().contains("\u001b"), "raw escape character must not be printed"));
  }

}
