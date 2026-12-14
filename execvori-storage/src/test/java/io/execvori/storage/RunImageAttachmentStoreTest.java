package io.execvori.storage;

import static org.junit.jupiter.api.Assertions.*;
import io.execvori.control.store.AttachmentStore;
import io.execvori.control.store.IdempotencyRequest;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreNotFoundException;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.Project;
import io.execvori.domain.Run;
import io.execvori.domain.Session;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RunImageAttachmentStoreTest {
    @TempDir Path directory;

    @Test
    void reviewedImageBindingIsAtomicImmutableAndRetainedByRetry() throws Exception {
        Path database = directory.resolve("images.db");
        Instant now = Instant.now();
        UUID session = UUID.randomUUID(), other = UUID.randomUUID(), attachment = UUID.randomUUID();
        UUID runId = UUID.randomUUID(), retryId = UUID.randomUUID();
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(8,8,BufferedImage.TYPE_INT_RGB), "png", output);
        byte[] image = output.toByteArray();
        String hash = AttachmentStore.sha256(image);
        var reference = new AttachmentStore.Reference(attachment, hash);
        var limits = new AttachmentStore.Limits(1024*1024, 2*1024*1024, 4*1024*1024, 10);
        try (var store = new SqliteExecutionStore(database)) {
            UUID project = UUID.randomUUID();
            store.createProject(new Project(project,"Images",directory,now));
            store.createSession(new Session(session,project,"stub",now));
            store.createSession(new Session(other,project,"stub",now));
            store.stageAttachment(session,attachment,"image.png","image/png",hash,image,now,limits);
            var attempt = new ManagedRun(Run.queued(runId,session,now),"Review image","normal",null);
            var key = IdempotencyRequest.of("start",session,"image-key","Review image","normal",attachment.toString(),hash);
            assertThrows(StoreConflictException.class, () -> store.createImageRun(attempt,key,
                    List.of(new AttachmentStore.Reference(attachment,"0".repeat(64)))));
            assertTrue(store.findRun(runId).isEmpty());
            var foreign = new ManagedRun(Run.queued(UUID.randomUUID(),other,now),"Other","normal",null);
            assertThrows(StoreNotFoundException.class, () -> store.createImageRun(foreign,null,List.of(reference)));
            assertTrue(store.findRun(foreign.run().id()).isEmpty());
            assertEquals(runId,store.createImageRun(attempt,key,List.of(reference)).run().id());
            var replay = new ManagedRun(Run.queued(UUID.randomUUID(),session,now),"Review image","normal",null);
            assertEquals(runId,store.createImageRun(replay,key,List.of(reference)).run().id());
            assertThrows(StoreConflictException.class, () -> store.deleteStagedAttachment(session,attachment));
            assertArrayEquals(image,store.runImages(runId).getFirst().bytes());
            var retry = new ManagedRun(Run.queued(retryId,session,now),"Review image","normal",runId);
            store.createRun(retry);
            assertEquals(store.runAttachments(runId),store.runAttachments(retryId));
        }
        try (var store = new SqliteExecutionStore(database)) {
            assertEquals(hash,store.runImages(retryId).getFirst().sha256());
            assertArrayEquals(image,store.runImages(runId).getFirst().bytes());
        }
    }
}
