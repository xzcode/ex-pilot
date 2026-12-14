package io.execvori.runtime.nativeapi;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkspaceFileReviewEditTest {
    @TempDir Path temporary;

    private Path root() throws IOException {
        Path root = Files.createDirectory(temporary.resolve("workspace")).toRealPath();
        boolean supported;
        try (var stream = Files.newDirectoryStream(root)) {
            supported = stream instanceof java.nio.file.SecureDirectoryStream<?>
                    && root.getFileSystem().supportedFileAttributeViews().contains("unix");
        }
        Assumptions.assumeTrue(supported, "Secure native file replacement is unavailable");
        return root;
    }

    @Test
    void conditionalSavePreservesTextAndOrdinaryModeAndRejectsStaleOrMissingPaths() throws Exception {
        Path root = root();
        Path file = Files.writeString(root.resolve("file.txt"), "old\r\n");
        var permissions = PosixFilePermissions.fromString("rw-r-----");
        Files.setPosixFilePermissions(file, permissions);
        var original = WorkspaceFileReview.read(root, "file.txt", false);
        assertTrue(original.editable());
        var result = WorkspaceFileReview.save(root, "file.txt", original.revision(), "new\r\n");
        assertTrue(result.saved());
        assertEquals("new\r\n", Files.readString(file));
        assertEquals(permissions, Files.getPosixFilePermissions(file));
        assertNotEquals(original.revision(), result.file().revision());
        assertFalse(WorkspaceFileReview.save(root, "file.txt", original.revision(), "stale").saved());
        Files.writeString(file, "external");
        assertFalse(WorkspaceFileReview.save(root, "file.txt", result.file().revision(), "stale").saved());
        assertEquals("external", Files.readString(file));
        var current = WorkspaceFileReview.read(root, "file.txt", false);
        Files.delete(file);
        assertFalse(WorkspaceFileReview.save(root, "file.txt", current.revision(), "recreate").saved());
        assertFalse(Files.exists(file));
        try (var entries = Files.list(root)) { assertEquals(0, entries.count()); }
    }

    @Test
    void createAndCopyNeverOverwriteAndDeleteRequiresCurrentReviewedText() throws Exception {
        Path root = root();
        var folder = WorkspaceFileReview.list(root, ".");
        assertTrue(folder.empty());
        assertTrue(folder.manageable());
        assertEquals("new.txt", WorkspaceFileReview.create(root, ".", folder.revision(), "new.txt").path());
        Path file = root.resolve("new.txt");
        assertTrue(Files.isRegularFile(file));
        assertEquals("", Files.readString(file));
        Files.writeString(file, "hello\r\n");
        var text = WorkspaceFileReview.read(root, "new.txt", false);
        var currentFolder = WorkspaceFileReview.list(root, ".");
        assertThrows(java.nio.file.FileAlreadyExistsException.class,
                () -> WorkspaceFileReview.create(root, ".", currentFolder.revision(), "new.txt"));
        assertThrows(IOException.class,
                () -> WorkspaceFileReview.create(root, ".", currentFolder.revision(), "../outside.txt"));
        assertThrows(IOException.class,
                () -> WorkspaceFileReview.create(root, ".", currentFolder.revision(), ".env"));
        assertEquals("copy.txt", WorkspaceFileReview.copy(root, ".", currentFolder.revision(), "copy.txt",
                "new.txt", text.revision()).path());
        assertEquals("hello\r\n", Files.readString(root.resolve("copy.txt")));
        assertEquals("hello\r\n", Files.readString(file));
        assertEquals(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(root.resolve("copy.txt")));
        Files.writeString(file, "external");
        assertNull(WorkspaceFileReview.deleteFile(root, "new.txt", text.revision()));
        assertNull(WorkspaceFileReview.copy(root, ".", WorkspaceFileReview.list(root, ".").revision(), "stale.txt",
                "new.txt", text.revision()));
        assertFalse(Files.exists(root.resolve("stale.txt")));
        var fresh = WorkspaceFileReview.read(root, "new.txt", false);
        assertEquals("delete-file", WorkspaceFileReview.deleteFile(root, "new.txt", fresh.revision()).operation());
        assertFalse(Files.exists(file));
        assertEquals("hello\r\n", Files.readString(root.resolve("copy.txt")));
    }

    @Test
    void emptyDirectoryRemovalChecksHiddenEntriesIdentityAndNeverRemovesRoot() throws Exception {
        Path root = root();
        Path child = Files.createDirectory(root.resolve("child"));
        var empty = WorkspaceFileReview.list(root, "child");
        assertTrue(empty.empty());
        Files.writeString(child.resolve(".env"), "hidden");
        assertFalse(WorkspaceFileReview.list(root, "child").empty());
        assertNull(WorkspaceFileReview.deleteDirectory(root, "child", empty.revision()));
        assertEquals("hidden", Files.readString(child.resolve(".env")));
        Files.delete(child.resolve(".env"));
        var fresh = WorkspaceFileReview.list(root, "child");
        Files.move(child, root.resolve("old-child"));
        Files.createDirectory(child);
        assertNull(WorkspaceFileReview.deleteDirectory(root, "child", fresh.revision()));
        assertTrue(Files.isDirectory(child));
        var current = WorkspaceFileReview.list(root, "child");
        assertEquals("child", WorkspaceFileReview.deleteDirectory(root, "child", current.revision()).path());
        assertFalse(Files.exists(child));
        assertThrows(IOException.class, () -> WorkspaceFileReview.deleteDirectory(root, ".",
                WorkspaceFileReview.list(root, ".").revision()));
        assertTrue(Files.isDirectory(root));
    }

    @Test
    void nativeMkdirAndRenameUseVerifiedDirectoryIdentityAndNeverReplaceDestination() throws Exception {
        Path root = root();
        // This test must exercise the native bridge on the explicitly supported CI targets,
        // not silently skip a missing symbol or incorrect ABI.
        boolean target = (com.sun.jna.Platform.isLinux() && System.getProperty("os.arch").matches("amd64|x86_64"))
                || (com.sun.jna.Platform.isMac() && System.getProperty("os.arch").matches("amd64|x86_64|aarch64|arm64"));
        Assumptions.assumeTrue(target, "No native mkdir/rename ABI for this platform");
        var folder = WorkspaceFileReview.list(root, ".");
        assertTrue(folder.nativeDirectoryOperations());
        var created = WorkspaceFileReview.createDirectory(root, ".", folder.revision(), "new folder");
        assertEquals("new folder", created.path());
        assertTrue(Files.isDirectory(root.resolve("new folder")));
        assertThrows(java.nio.file.FileAlreadyExistsException.class, () ->
                WorkspaceFileReview.createDirectory(root, ".", WorkspaceFileReview.list(root, ".").revision(), "new folder"));
        Path source = Files.writeString(root.resolve("source.txt"), "source\n");
        Files.writeString(root.resolve("occupied.txt"), "keep me");
        var reviewed = WorkspaceFileReview.read(root, "source.txt", false);
        assertThrows(java.nio.file.FileAlreadyExistsException.class, () ->
                WorkspaceFileReview.renameFile(root, "source.txt", reviewed.revision(), "occupied.txt"));
        assertEquals("keep me", Files.readString(root.resolve("occupied.txt")));
        assertTrue(Files.exists(source));
        assertThrows(IOException.class, () ->
                WorkspaceFileReview.renameFile(root, "source.txt", reviewed.revision(), "../outside.txt"));
        var renamed = WorkspaceFileReview.renameFile(root, "source.txt", reviewed.revision(), "renamed.txt");
        assertEquals("renamed.txt", renamed.path());
        assertTrue(Files.notExists(source));
        assertEquals("source\n", Files.readString(root.resolve("renamed.txt")));
        var empty = WorkspaceFileReview.list(root, "new folder");
        Files.writeString(root.resolve("new folder/.env"), "hidden");
        assertNull(WorkspaceFileReview.renameDirectory(root, "new folder", empty.revision(), "hidden-move"));
        Files.delete(root.resolve("new folder/.env"));
        var current = WorkspaceFileReview.list(root, "new folder");
        assertEquals("renamed folder", WorkspaceFileReview.renameDirectory(root, "new folder", current.revision(), "renamed folder").path());
        assertTrue(Files.notExists(root.resolve("new folder")));
        assertTrue(Files.isDirectory(root.resolve("renamed folder")));
        try (var nativeParent = PosixDirectoryOperations.open(root,
                Files.readAttributes(root, java.nio.file.attribute.BasicFileAttributes.class).fileKey())) {
            Path different = Files.createDirectory(temporary.resolve("other"));
            assertThrows(IOException.class, () -> nativeParent.verify(different,
                    Files.readAttributes(different, java.nio.file.attribute.BasicFileAttributes.class).fileKey()));
        }
    }

    @Test
    void instructionFilesAndLinksAreNotEditableAndSizeBoundsAreEnforced() throws Exception {
        Path root = root();
        Files.writeString(root.resolve("AGENTS.md"), "instructions");
        var instructions = WorkspaceFileReview.read(root, "AGENTS.md", false);
        assertFalse(instructions.editable());
        assertThrows(IOException.class, () -> WorkspaceFileReview.save(root, "AGENTS.md", instructions.revision(), "changed"));
        Path file = Files.writeString(root.resolve("file.txt"), "old");
        var initial = WorkspaceFileReview.read(root, "file.txt", false);
        assertThrows(IllegalArgumentException.class, () -> WorkspaceFileReview.save(root, "file.txt", initial.revision(), "x".repeat(WorkspaceFileReview.MAX_TEXT_BYTES + 1)));
        assertThrows(IOException.class, () -> WorkspaceFileReview.save(root, "file.txt", initial.revision(), "bad\0text"));
        Path outside = Files.writeString(temporary.resolve("outside.txt"), "private");
        Files.delete(file); Files.createSymbolicLink(file, outside);
        assertThrows(IOException.class, () -> WorkspaceFileReview.save(root, "file.txt", initial.revision(), "changed"));
        assertEquals("private", Files.readString(outside));
    }
}
