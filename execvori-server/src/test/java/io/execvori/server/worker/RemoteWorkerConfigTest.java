package io.execvori.server.worker;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class RemoteWorkerConfigTest {
    @Test void missingFileKeyIsLimitedToStubAndCreationTimeRemainsBound() throws Exception {
        FileTime created = FileTime.fromMillis(1_000);
        var missing = new DirectoryAttributes(created, null);
        String identity = RemoteWorkerConfig.workspaceIdentity(missing, List.of("stub"));
        assertEquals("stub-only:" + created, identity);
        assertNotEquals(identity, RemoteWorkerConfig.workspaceIdentity(
                new DirectoryAttributes(FileTime.fromMillis(1_001), null), List.of("stub")));
        assertThrows(IOException.class, () -> RemoteWorkerConfig.workspaceIdentity(missing, List.of("native-api")));
        assertThrows(IOException.class, () -> RemoteWorkerConfig.workspaceIdentity(missing, List.of("stub", "native-api")));
        assertNotEquals(identity, RemoteWorkerConfig.workspaceIdentity(
                new DirectoryAttributes(created, identity), List.of("stub")));
        assertTrue(RemoteWorkerConfig.workspaceIdentity(
                new DirectoryAttributes(created, "stable-key"), List.of("native-api")).startsWith("file-key:"));
    }

    private record DirectoryAttributes(FileTime creationTime, Object fileKey) implements BasicFileAttributes {
        @Override public FileTime lastModifiedTime() { return creationTime; }
        @Override public FileTime lastAccessTime() { return creationTime; }
        @Override public boolean isRegularFile() { return false; }
        @Override public boolean isDirectory() { return true; }
        @Override public boolean isSymbolicLink() { return false; }
        @Override public boolean isOther() { return false; }
        @Override public long size() { return 0; }
    }
}
