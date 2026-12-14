package io.execvori.storage;

import static org.junit.jupiter.api.Assertions.*;
import io.execvori.control.store.AttachmentStore;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreNotFoundException;
import io.execvori.domain.Project;
import io.execvori.domain.Session;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SessionAttachmentStoreTest {
    @TempDir Path directory;

    @Test
    void originalBytesSurviveRestartAndEveryMutationIsSessionScoped() {
        Path database = directory.resolve("attachments.db");
        var limits = new AttachmentStore.Limits(8, 12, 20, 3);
        UUID first = UUID.randomUUID(), second = UUID.randomUUID(), id = UUID.randomUUID();
        Instant now = Instant.now();
        byte[] bytes = {0, 1, 2, 3, (byte) 255, 5};
        byte[] original = bytes.clone();
        String hash = AttachmentStore.sha256(bytes);
        try (var store = new SqliteExecutionStore(database)) {
            UUID project = UUID.randomUUID();
            store.createProject(new Project(project, "Attachment fixture", directory, now));
            store.createSession(new Session(first, project, "stub", now));
            store.createSession(new Session(second, project, "stub", now));
            var saved = store.stageAttachment(first, id, "截图.png", "image/png", hash, bytes, now, limits);
            assertEquals(saved, store.stageAttachment(first, id, "截图.png", "image/png", hash, bytes, now.plusSeconds(1), limits));
            assertThrows(StoreConflictException.class, () -> store.stageAttachment(first, id, "other.png", "image/png", hash, bytes, now, limits));
            assertThrows(IllegalArgumentException.class, () -> store.stageAttachment(first, UUID.randomUUID(), "../bad", "image/png", hash, bytes, now, limits));
            assertThrows(IllegalArgumentException.class, () -> store.stageAttachment(first, UUID.randomUUID(), "bad.png", "image/png", "0".repeat(64), bytes, now, limits));
            assertThrows(StoreNotFoundException.class, () -> store.readAttachment(second, id));
            assertThrows(StoreNotFoundException.class, () -> store.deleteStagedAttachment(second, id));
            assertTrue(store.listAttachments(second, 10, 0).isEmpty());
            bytes[0] = 99;
            assertArrayEquals(original, store.readAttachment(first, id).bytes());
            byte[] read = store.readAttachment(first, id).bytes(); read[0] = 77;
            assertArrayEquals(original, store.readAttachment(first, id).bytes());
            store.stageAttachment(first, UUID.randomUUID(), "second.bin", "application/octet-stream", hash, original, now, limits);
            assertThrows(StoreConflictException.class, () -> store.stageAttachment(first, UUID.randomUUID(), "third.bin", "application/octet-stream", hash, original, now, limits));
        }
        try (var reopened = new SqliteExecutionStore(database)) {
            assertArrayEquals(original, reopened.readAttachment(first, id).bytes());
            assertEquals(hash, reopened.readAttachment(first, id).metadata().sha256());
            assertEquals(2, reopened.listAttachments(first, 10, 0).size());
            reopened.deleteStagedAttachment(first, id);
            assertThrows(StoreNotFoundException.class, () -> reopened.readAttachment(first, id));
            assertEquals(1, reopened.listAttachments(first, 10, 0).size());
        }
    }
}
