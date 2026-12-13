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
