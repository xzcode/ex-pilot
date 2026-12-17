package io.execvori.storage;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(OS.WINDOWS)
class WindowsWorkspaceIdentityTest {
    @TempDir Path directory;
    @Test void stableIdentitySurvivesContentsButNotReplacement() throws Exception {
        Path root=Files.createDirectory(directory.resolve("original")).toRealPath();
        var first=WindowsWorkspaceIdentity.read(root);
        Files.writeString(root.resolve("file.txt"),"test");
        assertEquals(first,WindowsWorkspaceIdentity.read(root));
        Path renamed=root.resolveSibling("moved");
        Files.move(root,renamed);
        assertEquals(first,WindowsWorkspaceIdentity.read(renamed.toRealPath()));
        Path replacement=Files.createDirectory(root).toRealPath();
        assertNotEquals(first,WindowsWorkspaceIdentity.read(replacement));
        assertThrows(java.io.IOException.class,()->WindowsWorkspaceIdentity.read(replacement.getRoot()));
        assertThrows(java.io.IOException.class,()->WindowsWorkspaceIdentity.read(renamed.resolve("file.txt").toRealPath()));
    }
}
