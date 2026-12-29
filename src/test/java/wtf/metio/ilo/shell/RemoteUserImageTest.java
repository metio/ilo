/*
 * SPDX-FileCopyrightText: The ilo Authors
 * SPDX-License-Identifier: 0BSD
 */
package wtf.metio.ilo.shell;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import uk.org.webcompere.systemstubs.environment.EnvironmentVariables;
import uk.org.webcompere.systemstubs.jupiter.SystemStub;
import uk.org.webcompere.systemstubs.jupiter.SystemStubsExtension;
import uk.org.webcompere.systemstubs.properties.SystemProperties;
import wtf.metio.ilo.errors.RuntimeIOException;

import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("RemoteUserImage")
class RemoteUserImageTest {

  @Nested
  @DisplayName("imageUser")
  class ImageUser {

    @Test
    @DisplayName("reads the user name from an inspect result")
    void name() {
      assertEquals("vscode", RemoteUserImage.imageUser("vscode\n"));
    }

    @Test
    @DisplayName("keeps only the user part of a user:group spec")
    void userAndGroup() {
      assertEquals("vscode", RemoteUserImage.imageUser("vscode:devs"));
    }

    @Test
    @DisplayName("returns null for an empty result")
    void empty() {
      assertNull(RemoteUserImage.imageUser("\n"));
    }

    @Test
    @DisplayName("returns null for a null result")
    void nullResult() {
      assertNull(RemoteUserImage.imageUser(null));
    }

    @Test
    @DisplayName("returns null when only a group is given")
    void groupOnly() {
      assertNull(RemoteUserImage.imageUser(":devs"));
    }
  }

  @Nested
  @DisplayName("userId")
  class UserId {

    private static final String ID = "uid=1000(node) gid=1000(node) groups=1000(node),27(sudo)";

    @Test
    @DisplayName("reads the uid from an id result")
    void uid() {
      assertEquals("1000", RemoteUserImage.userId(ID, "uid"));
    }

    @Test
    @DisplayName("reads the gid from an id result")
    void gid() {
      assertEquals("1000", RemoteUserImage.userId(ID, "gid"));
    }

    @Test
    @DisplayName("returns null when the field is absent")
    void absent() {
      assertNull(RemoteUserImage.userId("id: 'node': no such user", "uid"));
    }

    @Test
    @DisplayName("returns null for a null result")
    void nullResult() {
      assertNull(RemoteUserImage.userId(null, "uid"));
    }
  }

  @Nested
  @DisplayName("containerfile")
  class Containerfile {

    @Test
    @DisplayName("builds FROM the image for an image-based environment")
    void fromImage() {
      final var content = RemoteUserImage.containerfile("python:3", null, "vscode", "1000", "1000");
      assertAll("generated containerfile",
          () -> assertTrue(content.startsWith("FROM python:3\n"), content),
          () -> assertTrue(content.contains("USER root\n"), content),
          () -> assertTrue(content.contains("usermod -o -u 1000 -g 1000 vscode"), content),
          () -> assertTrue(content.contains("id -gn vscode"), content),
          () -> assertTrue(content.endsWith("USER vscode\n"), content));
    }

    @Test
    @DisplayName("layers the remap on top of an existing containerfile")
    void fromContainerfile() {
      final var base = "FROM debian\nRUN apt-get update\n";
      final var content = RemoteUserImage.containerfile(null, base, "node", "501", "20");
      assertAll("layered containerfile",
          () -> assertTrue(content.startsWith(base), content),
          () -> assertTrue(content.contains("usermod -o -u 501 -g 20 node"), content),
          () -> assertTrue(content.endsWith("USER node\n"), content));
    }
  }

  @Nested
  @DisplayName("tag")
  class Tag {

    @Test
    @DisplayName("derives a stable repository tag from the content")
    void stable() {
      final var content = RemoteUserImage.containerfile("python:3", null, "vscode", "1000", "1000");
      assertEquals(RemoteUserImage.tag(content), RemoteUserImage.tag(content));
      assertTrue(RemoteUserImage.tag(content).startsWith("ilo-remote-user:"), RemoteUserImage.tag(content));
    }

    @Test
    @DisplayName("differs for different content")
    void distinct() {
      final var one = RemoteUserImage.containerfile("python:3", null, "vscode", "1000", "1000");
      final var two = RemoteUserImage.containerfile("python:3", null, "vscode", "1001", "1001");
      assertNotEquals(RemoteUserImage.tag(one), RemoteUserImage.tag(two));
    }
  }

  @Nested
  @DisplayName("rewrite")
  @ExtendWith(SystemStubsExtension.class)
  class Rewrite {

    @SystemStub
    private EnvironmentVariables environment;

    @SystemStub
    private SystemProperties properties;

    @TempDir
    private Path home;

    @BeforeEach
    void isolateCache() {
      environment.set("XDG_CACHE_HOME", "");
      properties.set("user.home", home.toString());
    }

    @Test
    @DisplayName("points an image-based environment at a generated containerfile and derived tag")
    void imageBased() {
      final var options = new ShellOptions();
      options.image = "python:3";
      options.remoteUser = "vscode";

      RemoteUserImage.rewrite(options, options.image, options.containerfile, "1000", "1000");

      assertAll("rewritten options",
          () -> assertTrue(options.image.startsWith("ilo-remote-user:"), options.image),
          () -> assertTrue(options.containerfile != null && Files.exists(Path.of(options.containerfile))),
          () -> assertTrue(Files.readString(Path.of(options.containerfile)).startsWith("FROM python:3\n")),
          () -> assertEquals(Path.of(options.containerfile).getParent().toString(), options.context));
    }

    @Test
    @DisplayName("layers onto an existing containerfile and keeps its build context")
    void containerfileBased() throws Exception {
      final var base = Files.createTempFile("ilo-remote-user-base-", ".containerfile");
      Files.writeString(base, "FROM debian\n");
      final var options = new ShellOptions();
      options.image = "local/dev:latest";
      options.containerfile = base.toString();
      options.context = "/project";
      options.remoteUser = "node";

      RemoteUserImage.rewrite(options, options.image, options.containerfile, "501", "20");

      assertAll("layered options",
          () -> assertTrue(options.image.startsWith("ilo-remote-user:"), options.image),
          () -> assertTrue(Files.readString(Path.of(options.containerfile)).startsWith("FROM debian\n")),
          () -> assertTrue(Files.readString(Path.of(options.containerfile)).contains("usermod -o -u 501 -g 20 node")),
          () -> assertEquals("/project", options.context, "keeps the original build context"));
      Files.deleteIfExists(base);
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    @DisplayName("ignores a directory another user planted in the shared temp dir")
    void ignoresPlantedTempDirectory(@TempDir final Path shared) throws Exception {
      properties.set("java.io.tmpdir", shared.toString());
      final var sentinel = Files.writeString(home.resolve("sentinel"), "untouched");
      final var planted = Files.createDirectory(shared.resolve("ilo-" + System.getProperty("user.name")));
      Files.setPosixFilePermissions(planted, PosixFilePermissions.fromString("rwxrwxrwx"));
      final var hash = RemoteUserImage.tag(RemoteUserImage.containerfile("python:3", null, "node", "1000", "1000"))
          .substring("ilo-remote-user:".length());
      Files.createSymbolicLink(planted.resolve("remote-user-" + hash + ".containerfile"), sentinel);
      final var options = new ShellOptions();
      options.image = "python:3";
      options.remoteUser = "node";

      RemoteUserImage.rewrite(options, options.image, options.containerfile, "1000", "1000");

      assertAll("planted directory",
          () -> assertEquals("untouched", Files.readString(sentinel)),
          () -> assertFalse(Path.of(options.containerfile).startsWith(planted), options.containerfile));
    }

    @Test
    @DisplayName("writes below the user's home when XDG_CACHE_HOME is blank")
    void writesBelowHome() {
      final var expected = home.resolve(".cache").resolve("ilo").resolve("remote-user");
      assertEquals(expected, RemoteUserImage.directory());
      assertEquals(expected, rewritten().getParent());
    }

    @Test
    @DisplayName("writes below XDG_CACHE_HOME when it is set")
    void writesBelowXdgCacheHome(@TempDir final Path cache) {
      environment.set("XDG_CACHE_HOME", cache.toString());
      final var expected = cache.resolve("ilo").resolve("remote-user");
      assertEquals(expected, RemoteUserImage.directory());
      assertEquals(expected, rewritten().getParent());
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    @DisplayName("creates the directory and the file for the owner only")
    void createsPrivately() throws Exception {
      final var file = rewritten();
      assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file.getParent())));
      assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
    }

    @Test
    @DisplayName("yields the same path for the same definition and leaves no temp file")
    void repeatable() throws Exception {
      final var first = rewritten();
      final var content = Files.readString(first);
      assertEquals(first, rewritten());
      assertEquals(content, Files.readString(first));
      assertEquals(List.of(first), entries(first.getParent()));
    }

    @Test
    @DisplayName("replaces an existing file that holds other content")
    void replacesExistingFile() throws Exception {
      final var file = rewritten();
      Files.writeString(file, "FROM other\n");
      assertTrue(Files.readString(rewritten()).startsWith("FROM python:3\n"));
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    @DisplayName("replaces a symlink at the file name instead of following it")
    void replacesSymlink() throws Exception {
      final var sentinel = Files.writeString(home.resolve("sentinel"), "untouched");
      final var file = rewritten();
      Files.delete(file);
      Files.createSymbolicLink(file, sentinel);
      assertEquals(file, rewritten());
      assertEquals("untouched", Files.readString(sentinel));
      assertFalse(Files.isSymbolicLink(file));
    }

    @ParameterizedTest
    @ValueSource(strings = {"rwxrwx---", "rwx---rwx"})
    @EnabledOnOs({OS.LINUX, OS.MAC})
    @DisplayName("refuses a directory other users can write to")
    void refusesWritableDirectory(final String permissions) throws Exception {
      final var directory = Files.createDirectories(RemoteUserImage.directory());
      Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString(permissions));
      assertThrows(RuntimeIOException.class, this::rewritten);
      assertEquals(List.of(), entries(directory));
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    @DisplayName("refuses a symlink in place of the directory")
    void refusesSymlinkedDirectory(@TempDir final Path target) throws Exception {
      Files.createDirectories(RemoteUserImage.directory().getParent());
      Files.createSymbolicLink(RemoteUserImage.directory(), target);
      assertThrows(RuntimeIOException.class, this::rewritten);
      assertEquals(List.of(), entries(target));
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    @DisplayName("accepts a directory other users can only read")
    void acceptsReadableDirectory() throws Exception {
      final var directory = Files.createDirectories(RemoteUserImage.directory());
      Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwxr-xr-x"));
      assertTrue(Files.exists(rewritten()));
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    @DisplayName("refuses a directory owned by another user")
    void refusesForeignOwner() {
      final var exception = assertThrows(FileSystemException.class,
          () -> RemoteUserImage.requirePrivate(home, () -> "someone-else"));
      assertTrue(exception.getMessage().contains("not owned"), exception.getMessage());
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    @DisplayName("refuses a regular file in place of the directory")
    void refusesRegularFile() throws Exception {
      final var file = Files.createFile(home.resolve("file"));
      final var exception = assertThrows(FileSystemException.class,
          () -> RemoteUserImage.requirePrivate(file, Files.getOwner(file)));
      assertTrue(exception.getMessage().contains("not a directory"), exception.getMessage());
    }

    private Path rewritten() {
      final var options = new ShellOptions();
      options.image = "python:3";
      options.remoteUser = "node";
      RemoteUserImage.rewrite(options, options.image, options.containerfile, "1000", "1000");
      return Path.of(options.containerfile);
    }

    private static List<Path> entries(final Path directory) throws Exception {
      try (var files = Files.list(directory)) {
        return files.toList();
      }
    }
  }

  @Nested
  @DisplayName("failures")
  @ExtendWith(SystemStubsExtension.class)
  class Failures {

    @Test
    @DisplayName("reports an unreadable existing containerfile")
    void unreadableContainerfile() {
      final var options = new ShellOptions();
      options.image = "local/dev:latest";
      options.containerfile = "/does/not/exist/Containerfile";
      options.remoteUser = "node";
      assertThrows(RuntimeIOException.class, () -> RemoteUserImage.rewrite(options, options.image, options.containerfile, "1000", "1000"));
    }

    @Test
    @DisplayName("reports a generated containerfile that cannot be written")
    void unwritableCacheDirectory(@TempDir final Path directory, final EnvironmentVariables environment) throws Exception {
      // Point the cache dir at a regular file: creating a subdirectory under it fails on every OS,
      // whereas a non-existent path would be created silently on Windows.
      final var file = Files.createFile(directory.resolve("not-a-directory"));
      environment.set("XDG_CACHE_HOME", file.toString());
      final var options = new ShellOptions();
      options.image = "python:3";
      options.remoteUser = "node";
      assertThrows(RuntimeIOException.class, () -> RemoteUserImage.rewrite(options, options.image, options.containerfile, "1000", "1000"));
    }
  }

}
