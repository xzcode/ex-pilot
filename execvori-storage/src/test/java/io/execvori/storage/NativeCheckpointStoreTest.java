package io.execvori.storage;

import static org.junit.jupiter.api.Assertions.*;

import io.execvori.control.store.IdempotencyRequest;
import io.execvori.control.store.RunCheckpoint;
import io.execvori.control.store.RunOperation;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreException;
import io.execvori.domain.ApprovalStatus;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.Project;
import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.domain.WorkspaceAuthorization;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RuntimeCheckpoint;
import io.execvori.runtime.spi.RuntimeEvent;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Actual SQLite transactions, crash/reopen states and concurrent duplicate requests. */
class NativeCheckpointStoreTest {
    @TempDir Path directory;
    private final Instant now = Instant.parse("2026-12-01T10:00:00Z");

    private Session session(SqliteExecutionStore store) {
        Project project = store.createProject(new Project(UUID.randomUUID(), "Native", directory, now));
        return store.createSession(new Session(UUID.randomUUID(), project.id(), "native-api", now));
    }

    private ManagedRun candidate(Session session, UUID previous) {
        return new ManagedRun(Run.queued(UUID.randomUUID(), session.id(), now.plusSeconds(20)), "Original task — 输入", "normal", previous);
    }

    private ManagedRun running(SqliteExecutionStore store, Session session) {
        ManagedRun run = store.createRun(new ManagedRun(Run.queued(UUID.randomUUID(), session.id(), now), "Original task — 输入", "normal", null));
        store.claimRun(run.run().id(), null, now.plusSeconds(1));
        return run;
    }

    private RuntimeCheckpoint checkpoint(String phase) {
        return new RuntimeCheckpoint("execvori-native-v1", "{\"phase\":\"" + phase + "\",\"privateContext\":\"secret fixture text\"}",
                "One complete model turn; " + phase);
    }

    @Test
    void intentAndCheckpointEventsCommitTogetherAndCompletionFailureLeavesUncertainty() throws Exception {
        Path database = directory.resolve("atomic.db");
        UUID runId;
        List<RuntimeEvent> retained;
        try (var store = new SqliteExecutionStore(database)) {
            runId = running(store, session(store)).run().id();
            store.saveCheckpoint(runId, checkpoint("MODEL_READY"), now.plusSeconds(2));
            store.beginOperation(runId, "model-1", "model", "First model request", now.plusSeconds(3));
            RunCheckpoint before = store.findCheckpoint(runId).orElseThrow();
            long sequence = store.readEvents(runId, 0, 100).lastSequence();
            sql(database, "CREATE TRIGGER reject_checkpoint BEFORE INSERT ON events WHEN NEW.type='CHECKPOINT_SAVED' "
                    + "BEGIN SELECT RAISE(ABORT,'injected checkpoint failure'); END");
            assertThrows(StoreException.class,
                    () -> store.completeOperation(runId, "model-1", checkpoint("TOOLS_READY"), now.plusSeconds(4)));
            assertEquals(before, store.findCheckpoint(runId).orElseThrow());
            assertEquals(RunOperation.Status.STARTED, store.pendingOperation(runId).orElseThrow().status());
            assertEquals(sequence, store.readEvents(runId, 0, 100).lastSequence());
            sql(database, "DROP TRIGGER reject_checkpoint");
            store.completeOperation(runId, "model-1", checkpoint("TOOLS_READY"), now.plusSeconds(4));
            assertTrue(store.pendingOperation(runId).isEmpty());
            assertEquals(2, store.findCheckpoint(runId).orElseThrow().revision());
            assertEquals(RunOperation.Status.COMPLETED, store.operations(runId).getFirst().status());
            assertThrows(StoreConflictException.class,
                    () -> store.beginOperation(runId, "model-1", "model", "Duplicate", now.plusSeconds(5)));
            retained = store.readEvents(runId, 0, 100).events();
            assertEquals(List.of(EventType.STATE_CHANGED, EventType.CHECKPOINT_SAVED, EventType.OPERATION_STARTED,
                    EventType.CHECKPOINT_SAVED), retained.stream().map(RuntimeEvent::type).toList());
            assertFalse(retained.toString().contains("secret fixture text"), "The event stream must not contain the saved context");
        }
        try (var reopened = new SqliteExecutionStore(database)) {
            assertEquals(retained, reopened.readEvents(runId, 0, 100).events());
            assertEquals(2, reopened.findCheckpoint(runId).orElseThrow().revision());
            assertThrows(StoreConflictException.class,
                    () -> reopened.beginOperation(runId, "model-1", "model", "Duplicate after restart", now.plusSeconds(6)));
        }
    }

    @Test
    void restartWithAnInFlightApprovedToolRetainsUncertaintyEvenAfterGuardReconciliation() {
        Path database = directory.resolve("uncertain.db");
        Session session;
        UUID runId;
        UUID approvalId = UUID.randomUUID();
        try (var store = new SqliteExecutionStore(database)) {
            session = session(store);
            store.saveWorkspaceAuthorization(new WorkspaceAuthorization(session.projectId(), directory.toString(), true, now));
            ManagedRun run = store.createRun(new ManagedRun(Run.queued(UUID.randomUUID(), session.id(), now),
                    "Original task — 输入", "normal", null));
            runId = run.run().id();
            store.claimRun(runId, directory.toString(), now.plusSeconds(1));
            store.saveCheckpoint(runId, checkpoint("TOOLS_READY"), now.plusSeconds(2));
            store.beginOperation(runId, "tool-write_1", "tool", "write_file", now.plusSeconds(3));
            store.requestApproval(runId, approvalId, "Review actual file mutation", now.plusSeconds(4));
        }
        try (var store = new SqliteExecutionStore(database)) {
            store.recoverInterrupted(now.plusSeconds(10));
            assertEquals(ApprovalStatus.EXPIRED, store.findApproval(approvalId).orElseThrow().status());
            assertEquals(RunState.PAUSED, store.findRun(runId).orElseThrow().run().state());
            assertEquals("tool-write_1", store.pendingOperation(runId).orElseThrow().operationId());
            store.reconcileWorkspaceGuard(session.projectId(), runId);
            RunCheckpoint saved = store.findCheckpoint(runId).orElseThrow();
            assertThrows(StoreConflictException.class, () -> store.createResumedRun(candidate(session, runId), runId,
                    saved.revision(), saved.sha256(), null));
            assertEquals(1, store.listRuns(session.id(), 100, 0).size());
            assertTrue(store.resumedRunId(runId).isEmpty());
        }
    }

    @Test
    @Timeout(20)
    void oneContinuationConsumesASafeCheckpointAtomicallyAndRetainsSourceHistory() throws Exception {
        Path database = directory.resolve("resume.db");
        try (var store = new SqliteExecutionStore(database)) {
            Session session = session(store);
            ManagedRun source = running(store, session);
            UUID runId = source.run().id();
            store.saveCheckpoint(runId, checkpoint("MODEL_READY"), now.plusSeconds(2));
            store.beginOperation(runId, "model-1", "model", "First model turn", now.plusSeconds(2));
            store.completeOperation(runId, "model-1", checkpoint("MODEL_READY"), now.plusSeconds(2));
            store.pauseRun(runId, "Stopped safely", now.plusSeconds(3));
            RunCheckpoint saved = store.findCheckpoint(runId).orElseThrow();
            List<RuntimeEvent> history = store.readEvents(runId, 0, 100).events();
            assertThrows(StoreConflictException.class, () -> store.createResumedRun(candidate(session, runId), runId,
                    saved.revision() + 1, saved.sha256(), null));
            assertThrows(StoreConflictException.class, () -> store.createResumedRun(candidate(session, runId), runId,
                    saved.revision(), "0".repeat(64), null));
            IdempotencyRequest key = IdempotencyRequest.of("resume", runId, "resume-key", "true");
            List<Callable<ManagedRun>> calls = new ArrayList<>();
            for (int i = 0; i < 12; ++i) calls.add(() -> store.createResumedRun(candidate(session, runId), runId,
                    saved.revision(), saved.sha256(), key));
            List<ManagedRun> results = new ArrayList<>();
            try (var executor = Executors.newFixedThreadPool(4)) {
                for (var future : executor.invokeAll(calls)) results.add(future.get(5, TimeUnit.SECONDS));
            }
            UUID child = results.getFirst().run().id();
            assertTrue(results.stream().allMatch(result -> result.run().id().equals(child)));
            assertEquals(2, store.listRuns(session.id(), 100, 0).size());
            assertEquals(child, store.resumedRunId(runId).orElseThrow());
            assertEquals(saved, store.findResumeCheckpoint(child).orElseThrow());
            assertEquals(saved.checkpoint(), store.findCheckpoint(child).orElseThrow().checkpoint());
            assertEquals(history, store.readEvents(runId, 0, 100).events());
            assertEquals(RunState.PAUSED, store.findRun(runId).orElseThrow().run().state());
            assertTrue(store.hasUnfinishedRuns(session.projectId()), "The child is still queued");
            assertThrows(StoreConflictException.class, () -> store.createResumedRun(candidate(session, runId), runId,
                    saved.revision(), saved.sha256(), IdempotencyRequest.of("resume", runId, "another-key", "true")));
            store.claimRun(child, null, now.plusSeconds(21));
            assertThrows(StoreConflictException.class,
                    () -> store.beginOperation(child, "model-1", "model", "Reused source identity", now.plusSeconds(22)));
            store.cancelRun(child, now.plusSeconds(23));
            assertFalse(store.hasUnfinishedRuns(session.projectId()), "A consumed paused source must not permanently block cleanup");
        }
    }

    @Test
    void failedContinuationEventRollsBackChildConsumptionSeedAndIdempotency() throws Exception {
        Path database = directory.resolve("resume-rollback.db");
        try (var store = new SqliteExecutionStore(database)) {
            Session session = session(store);
            UUID runId = running(store, session).run().id();
            store.saveCheckpoint(runId, checkpoint("MODEL_READY"), now.plusSeconds(2));
            store.pauseRun(runId, "Stopped", now.plusSeconds(3));
            RunCheckpoint saved = store.findCheckpoint(runId).orElseThrow();
            IdempotencyRequest key = IdempotencyRequest.of("resume", runId, "key", "true");
            ManagedRun child = candidate(session, runId);
            sql(database, "CREATE TRIGGER reject_resume BEFORE INSERT ON events WHEN NEW.type='RUN_RESUMED' "
                    + "BEGIN SELECT RAISE(ABORT,'injected continuation failure'); END");
            assertThrows(StoreException.class, () -> store.createResumedRun(child, runId, saved.revision(), saved.sha256(), key));
            assertTrue(store.findRun(child.run().id()).isEmpty());
            assertTrue(store.findIdempotentRun(key).isEmpty());
            assertTrue(store.resumedRunId(runId).isEmpty());
            sql(database, "DROP TRIGGER reject_resume");
            assertEquals(child, store.createResumedRun(child, runId, saved.revision(), saved.sha256(), key));
        }
    }

    @Test
    @Timeout(20)
    void submissionKeysDeduplicateConcurrentRequestsAndSurviveTerminalStateAndReopen() throws Exception {
        Path database = directory.resolve("keys.db");
        UUID runId;
        Session session;
        IdempotencyRequest key;
        try (var store = new SqliteExecutionStore(database)) {
            session = session(store);
            key = IdempotencyRequest.of("start", session.id(), "same.key:001", "Original task — 输入", "normal");
            List<Callable<ManagedRun>> calls = new ArrayList<>();
            for (int i = 0; i < 20; ++i) calls.add(() -> store.createRun(candidate(session, null), key));
            List<ManagedRun> results = new ArrayList<>();
            try (var executor = Executors.newFixedThreadPool(5)) {
                for (var future : executor.invokeAll(calls)) results.add(future.get(5, TimeUnit.SECONDS));
            }
            runId = results.getFirst().run().id();
            assertTrue(results.stream().allMatch(result -> result.run().id().equals(runId)));
            assertEquals(1, store.listRuns(session.id(), 100, 0).size());
            assertThrows(StoreConflictException.class, () -> store.findIdempotentRun(
                    IdempotencyRequest.of("start", session.id(), key.key(), "Different input", "normal")));
            assertTrue(store.findIdempotentRun(null).isEmpty());
            store.cancelRun(runId, now.plusSeconds(21));
        }
        try (var store = new SqliteExecutionStore(database)) {
            ManagedRun duplicate = store.createRun(candidate(session, null), key);
            assertEquals(runId, duplicate.run().id());
            assertEquals(RunState.CANCELED, duplicate.run().state());
            IdempotencyRequest retry = IdempotencyRequest.of("retry", runId, key.key());
            ManagedRun child = store.createRun(candidate(session, runId), retry);
            assertNotEquals(runId, child.run().id());
            assertEquals(2, store.listRuns(session.id(), 100, 0).size());
        }
    }

    @Test
    void cooperativePauseCommitsCurrentOutcomeButRefusesNextIntentAndDoesNotImplyCancellation() {
        try (var store = new SqliteExecutionStore(directory.resolve("pause.db"))) {
            Session session = session(store);
            UUID runId = running(store, session).run().id();
            store.saveCheckpoint(runId, checkpoint("MODEL_READY"), now.plusSeconds(2));
            store.beginOperation(runId, "model-1", "model", "Current model request", now.plusSeconds(3));
            store.requestCheckpointPause(runId, now.plusSeconds(4));
            long cursor = store.readEvents(runId, 0, 100).lastSequence();
            store.requestCheckpointPause(runId, now.plusSeconds(5));
            assertEquals(cursor, store.readEvents(runId, 0, 100).lastSequence());
            assertTrue(store.isCheckpointPauseRequested(runId));
            assertNull(store.findRun(runId).orElseThrow().cancellationRequestedAt());
            assertThrows(StoreConflictException.class, () -> store.saveCheckpoint(runId, checkpoint("TOOLS_READY"), now.plusSeconds(5)));
            store.completeOperation(runId, "model-1", checkpoint("TOOLS_READY"), now.plusSeconds(6));
            assertThrows(StoreConflictException.class,
                    () -> store.beginOperation(runId, "tool-write", "tool", "write_file", now.plusSeconds(7)));
            store.pauseRun(runId, "Paused at checkpoint", now.plusSeconds(8));
            RunCheckpoint saved = store.findCheckpoint(runId).orElseThrow();
            ManagedRun child = store.createResumedRun(candidate(session, runId), runId, saved.revision(), saved.sha256(), null);
            assertFalse(store.isCheckpointPauseRequested(child.run().id()));
        }
    }

    @Test
    void malformedUnicodeCannotRetrieveAnExistingLiteralQuestionMarkRequest() {
        try (var store = new SqliteExecutionStore(directory.resolve("unicode-idempotency.db"))) {
            Session session = session(store);
            IdempotencyRequest question = IdempotencyRequest.of("start", session.id(), "unicode-key", "?", "normal");
            ManagedRun original = store.createRun(new ManagedRun(Run.queued(UUID.randomUUID(), session.id(), now),
                    "?", "normal", null), question);
            for (String malformed : List.of("\uD800", "\uDC00")) {
                assertThrows(IllegalArgumentException.class, () -> store.findIdempotentRun(
                        IdempotencyRequest.of("start", session.id(), question.key(), malformed, "normal")));
            }
            assertEquals(original, store.findIdempotentRun(question).orElseThrow());
            assertThrows(StoreConflictException.class, () -> store.findIdempotentRun(
                    IdempotencyRequest.of("start", session.id(), question.key(), "\uFFFD", "normal")));
            assertEquals(1, store.listRuns(session.id(), 10, 0).size());
        }
    }

    @Test
    void cancellationAndPausedStatesRejectNewJournalWritesAndControlEventsCannotBeForged() {
        try (var store = new SqliteExecutionStore(directory.resolve("boundaries.db"))) {
            UUID runId = running(store, session(store)).run().id();
            store.saveCheckpoint(runId, checkpoint("MODEL_READY"), now.plusSeconds(2));
            var saved = store.findCheckpoint(runId).orElseThrow();
            assertThrows(StoreConflictException.class, () -> store.append(runId, UUID.randomUUID(), "native-api", EventType.CHECKPOINT_SAVED,
                    new EventPayload.CheckpointSaved(1, saved.checkpoint().format(), saved.sha256(), "Spoofed"),
                    RunState.RUNNING, RunState.RUNNING, now.plusSeconds(3)));
            store.requestCancellation(runId, now.plusSeconds(3));
            assertThrows(StoreConflictException.class,
                    () -> store.beginOperation(runId, "model-1", "model", "Request", now.plusSeconds(4)));
            assertThrows(StoreConflictException.class, () -> store.saveCheckpoint(runId, checkpoint("MODEL_READY"), now.plusSeconds(4)));
            assertThrows(StoreConflictException.class, () -> store.requestCheckpointPause(runId, now.plusSeconds(4)));
            store.recoverInterrupted(now.plusSeconds(5));
            assertThrows(StoreConflictException.class, () -> store.saveCheckpoint(runId, checkpoint("MODEL_READY"), now.plusSeconds(6)));
        }
    }

    @Test
    void changedCheckpointBytesAreRejectedBeforeRecoveryOrContinuation() throws Exception {
        Path database = directory.resolve("corrupt.db");
        try (var store = new SqliteExecutionStore(database)) {
            Session session = session(store);
            UUID runId = running(store, session).run().id();
            store.saveCheckpoint(runId, checkpoint("MODEL_READY"), now.plusSeconds(2));
            store.pauseRun(runId, "Stopped", now.plusSeconds(3));
            var saved = store.findCheckpoint(runId).orElseThrow();
            sql(database, "UPDATE runtime_checkpoints SET content='changed bytes'");
            assertThrows(StoreException.class, () -> store.findCheckpoint(runId));
            assertThrows(StoreException.class, () -> store.createResumedRun(candidate(session, runId), runId,
                    saved.revision(), saved.sha256(), null));
            assertEquals(1, store.listRuns(session.id(), 100, 0).size());
        }
    }

    private static void sql(Path database, String sql) throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database); var statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
