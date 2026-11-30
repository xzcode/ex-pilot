package io.execvori.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreException;
import io.execvori.control.store.StoreNotFoundException;
import io.execvori.domain.ApprovalStatus;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.Project;
import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RuntimeEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

class SqliteExecutionStoreTest {
    @TempDir Path temporary;
    private final Instant now = Instant.parse("2026-11-30T10:00:00Z");

    private Session session(SqliteExecutionStore store) {
        Project project = store.createProject(new Project(UUID.randomUUID(), "本地项目", temporary, now));
        return store.createSession(new Session(UUID.randomUUID(), project.id(), "stub", now));
    }

    private ManagedRun queued(SqliteExecutionStore store, Session session) {
        return store.createRun(new ManagedRun(Run.queued(UUID.randomUUID(), session.id(), now),
                "Preserve 输入 and punctuation ' safely", "normal", null));
    }

    private RuntimeEvent start(SqliteExecutionStore store, ManagedRun run) {
        return store.append(run.run().id(), UUID.randomUUID(), "control", EventType.STATE_CHANGED,
                new EventPayload.StateChanged(RunState.QUEUED, RunState.RUNNING), RunState.QUEUED, RunState.RUNNING, now.plusSeconds(1));
    }

    private RuntimeEvent finish(SqliteExecutionStore store, UUID runId, RunState from, RunState to, Instant time) {
        return store.append(runId, UUID.randomUUID(), "stub", EventType.RUN_FINISHED,
                new EventPayload.RunFinished(to, "Fixture finished"), from, to, time);
    }

    @Test
    void diskReopenPreservesInputsStableEventIdsAndAtomicReplayCursor() {
        Path database = temporary.resolve("reopen.db");
        Session session;
        ManagedRun run;
        List<RuntimeEvent> original;
        try (var store = new SqliteExecutionStore(database)) {
            session = session(store);
            run = queued(store, session);
            start(store, run);
            store.append(run.run().id(), UUID.randomUUID(), "stub", EventType.TEXT_DELTA,
                    new EventPayload.TextDelta("Unicode 你好"), RunState.RUNNING, RunState.RUNNING, now.plusSeconds(2));
            finish(store, run.run().id(), RunState.RUNNING, RunState.SUCCEEDED, now.plusSeconds(3));
            original = store.readEvents(run.run().id(), 0, 100).events();
        }
        assertTrue(Files.exists(database));
        try (var store = new SqliteExecutionStore(database)) {
            assertEquals(session, store.findSession(session.id()).orElseThrow());
            assertEquals(run.prompt(), store.findRun(run.run().id()).orElseThrow().prompt());
            assertEquals("本地项目", store.listProjects(10, 0).getFirst().name());
            assertEquals(original, store.readEvents(run.run().id(), 0, 100).events());
            var page = store.readEvents(run.run().id(), 1, 1);
            assertTrue(page.terminal());
            assertEquals(3, page.lastSequence());
            assertEquals(List.of(original.get(1)), page.events());
            assertThrows(UnsupportedOperationException.class, () -> page.events().clear());
            assertTrue(store.readEvents(run.run().id(), 3, 10).events().isEmpty());
        }
    }

    @Test
    void repeatedSourceEventIsStableAfterStateAdvancesButDifferentDuplicateConflicts() {
        try (var store = new SqliteExecutionStore(temporary.resolve("dedupe.db"))) {
            var run = queued(store, session(store));
            var started = start(store, run);
            finish(store, run.run().id(), RunState.RUNNING, RunState.SUCCEEDED, now.plusSeconds(2));
            var replayed = store.append(run.run().id(), started.eventId(), "control", EventType.STATE_CHANGED,
                    started.payload(), RunState.QUEUED, RunState.RUNNING, now.plusSeconds(100));
            assertEquals(started, replayed);
            assertThrows(StoreConflictException.class, () -> store.append(run.run().id(), started.eventId(), "other-source",
                    started.type(), started.payload(), RunState.QUEUED, RunState.RUNNING, now.plusSeconds(100)));
            assertThrows(StoreConflictException.class, () -> store.append(run.run().id(), UUID.randomUUID(), "stub",
                    EventType.TEXT_DELTA, new EventPayload.TextDelta("late"), RunState.RUNNING, RunState.RUNNING, now.plusSeconds(100)));
            assertEquals(2, store.readEvents(run.run().id(), 0, 100).lastSequence());
        }
    }

    @Test
    void failedEventInsertRollsBackStateAndLeavesNoSequenceGap() throws Exception {
        Path database = temporary.resolve("rollback.db");
        try (var store = new SqliteExecutionStore(database)) {
            var run = queued(store, session(store));
            start(store, run);
            var before = store.findRun(run.run().id()).orElseThrow();
            // A real SQLite failure after UPDATE runs exercises the actual transaction rollback.
            try (var fault = DriverManager.getConnection("jdbc:sqlite:" + database); var statement = fault.createStatement()) {
                statement.execute("CREATE TRIGGER fail_completion BEFORE INSERT ON events WHEN NEW.type='RUN_FINISHED' "
                        + "BEGIN SELECT RAISE(ABORT,'injected event failure'); END");
            }
            assertThrows(StoreException.class,
                    () -> finish(store, run.run().id(), RunState.RUNNING, RunState.SUCCEEDED, now.plusSeconds(2)));
            assertEquals(before, store.findRun(run.run().id()).orElseThrow());
            assertEquals(1, store.readEvents(run.run().id(), 0, 100).lastSequence());
            try (var fault = DriverManager.getConnection("jdbc:sqlite:" + database); var statement = fault.createStatement()) {
                statement.execute("DROP TRIGGER fail_completion");
            }
            assertEquals(2, finish(store, run.run().id(), RunState.RUNNING, RunState.SUCCEEDED, now.plusSeconds(2)).sequence());
        }
    }

    @Test
    void rejectedTransitionsAndApprovalInsertRollbackDoNotChangeRecords() {
        try (var store = new SqliteExecutionStore(temporary.resolve("invalid.db"))) {
            var run = queued(store, session(store));
            assertThrows(StoreConflictException.class,
                    () -> finish(store, run.run().id(), RunState.RUNNING, RunState.SUCCEEDED, now.plusSeconds(1)));
            assertEquals(RunState.QUEUED, store.findRun(run.run().id()).orElseThrow().run().state());
            assertEquals(0, store.readEvents(run.run().id(), 0, 10).lastSequence());
            start(store, run);
            UUID approvalId = UUID.randomUUID();
            assertThrows(StoreConflictException.class,
                    () -> store.requestApproval(run.run().id(), approvalId, "Simulated approval", now));
            assertTrue(store.findApproval(approvalId).isEmpty());
            assertEquals(RunState.RUNNING, store.findRun(run.run().id()).orElseThrow().run().state());
            assertEquals(1, store.readEvents(run.run().id(), 0, 10).lastSequence());
        }
    }

    @Test
    void queueIsFifoPerSessionAndCannotStartTwoAttemptsInOneSession() {
        try (var store = new SqliteExecutionStore(temporary.resolve("queue.db"))) {
            Session a = session(store);
            Session b = session(store);
            var a1 = queued(store, a);
            var a2 = queued(store, a);
            var b1 = queued(store, b);
            assertEquals(List.of(a1, b1), store.queuedRuns(100));
            start(store, a1);
            assertEquals(List.of(b1), store.queuedRuns(100));
            assertThrows(StoreConflictException.class, () -> start(store, a2));
            store.requestApproval(a1.run().id(), UUID.randomUUID(), "Wait for user", now.plusSeconds(2));
            assertEquals(List.of(b1), store.queuedRuns(100));
            store.cancelRun(a1.run().id(), now.plusSeconds(3));
            assertEquals(List.of(a2, b1), store.queuedRuns(100));
        }
    }

    @Test
    void approvalDecisionIsAtomicIdempotentAndCannotBeBypassedOrReversed() {
        try (var store = new SqliteExecutionStore(temporary.resolve("approval.db"))) {
            var run = queued(store, session(store));
            start(store, run);
            UUID approvalId = UUID.randomUUID();
            var pending = store.requestApproval(run.run().id(), approvalId, "Approve fixture step", now.plusSeconds(2));
            assertEquals(pending, store.requestApproval(run.run().id(), approvalId, pending.description(), now.plusSeconds(3)));
            assertEquals(RunState.WAITING_APPROVAL, store.findRun(run.run().id()).orElseThrow().run().state());
            assertThrows(StoreConflictException.class, () -> store.append(run.run().id(), UUID.randomUUID(), "control",
                    EventType.STATE_CHANGED, new EventPayload.StateChanged(RunState.WAITING_APPROVAL, RunState.RUNNING),
                    RunState.WAITING_APPROVAL, RunState.RUNNING, now.plusSeconds(3)));
            var approved = store.decideApproval(approvalId, true, now.plusSeconds(4));
            assertEquals(ApprovalStatus.APPROVED, approved.status());
            assertEquals(approved, store.decideApproval(approvalId, true, now.plusSeconds(5)));
            assertThrows(StoreConflictException.class, () -> store.decideApproval(approvalId, false, now.plusSeconds(5)));
            assertEquals(3, store.readEvents(run.run().id(), 0, 100).lastSequence());
            store.append(run.run().id(), UUID.randomUUID(), "control", EventType.STATE_CHANGED,
                    new EventPayload.StateChanged(RunState.WAITING_APPROVAL, RunState.RUNNING),
                    RunState.WAITING_APPROVAL, RunState.RUNNING, now.plusSeconds(6));
            finish(store, run.run().id(), RunState.RUNNING, RunState.SUCCEEDED, now.plusSeconds(7));
            assertEquals(approved, store.decideApproval(approvalId, true, now.plusSeconds(8)));
        }
    }

    @Test
    void cancellationExpiresPendingApprovalBeforeFinalEventAndIsIdempotent() {
        try (var store = new SqliteExecutionStore(temporary.resolve("cancel.db"))) {
            var run = queued(store, session(store));
            start(store, run);
            UUID approvalId = UUID.randomUUID();
            store.requestApproval(run.run().id(), approvalId, "Wait", now.plusSeconds(2));
            var canceled = store.cancelRun(run.run().id(), now.plusSeconds(3));
            assertEquals(RunState.CANCELED, canceled.run().state());
            assertEquals(canceled, store.cancelRun(run.run().id(), now.plusSeconds(4)));
            var page = store.readEvents(run.run().id(), 0, 100);
            assertEquals(List.of(EventType.STATE_CHANGED, EventType.APPROVAL_REQUESTED,
                    EventType.APPROVAL_RESOLVED, EventType.RUN_FINISHED), page.events().stream().map(RuntimeEvent::type).toList());
            assertEquals(ApprovalStatus.EXPIRED, ((EventPayload.ApprovalResolved) page.events().get(2).payload()).status());
            assertEquals(ApprovalStatus.EXPIRED, store.findApproval(approvalId).orElseThrow().status());
            assertThrows(StoreConflictException.class, () -> store.decideApproval(approvalId, true, now.plusSeconds(4)));
            assertEquals(4, page.lastSequence());
        }
    }

    @Test
    void runtimeFailureWhileWaitingAlsoExpiresPendingApprovalAtomically() {
        try (var store = new SqliteExecutionStore(temporary.resolve("failure.db"))) {
            var run = queued(store, session(store));
            start(store, run);
            UUID approvalId = UUID.randomUUID();
            store.requestApproval(run.run().id(), approvalId, "Wait", now.plusSeconds(2));
            finish(store, run.run().id(), RunState.WAITING_APPROVAL, RunState.FAILED, now.plusSeconds(3));
            var events = store.readEvents(run.run().id(), 0, 100).events();
            assertEquals(EventType.APPROVAL_RESOLVED, events.get(events.size() - 2).type());
            assertEquals(EventType.RUN_FINISHED, events.getLast().type());
            assertEquals(ApprovalStatus.EXPIRED, store.findApproval(approvalId).orElseThrow().status());
        }
    }

    @Test
    void reopeningPausesInterruptedWorkExpiresApprovalAndPreservesQueueAndTerminalRuns() {
        Path database = temporary.resolve("recover.db");
        List<UUID> interrupted = new ArrayList<>();
        UUID approvalId = UUID.randomUUID();
        UUID queuedId;
        UUID pausedId;
        UUID succeededId;
        try (var store = new SqliteExecutionStore(database)) {
            for (RunState state : List.of(RunState.RUNNING, RunState.WAITING_APPROVAL, RunState.RECOVERING)) {
                var run = queued(store, session(store));
                start(store, run);
                interrupted.add(run.run().id());
                if (state == RunState.WAITING_APPROVAL) {
                    store.requestApproval(run.run().id(), approvalId, "Interrupted approval", now.plusSeconds(2));
                } else if (state == RunState.RECOVERING) {
                    store.append(run.run().id(), UUID.randomUUID(), "control", EventType.STATE_CHANGED,
                            new EventPayload.StateChanged(RunState.RUNNING, state), RunState.RUNNING, state, now.plusSeconds(2));
                }
            }
            queuedId = queued(store, session(store)).run().id();
            var paused = queued(store, session(store));
            pausedId = paused.run().id();
            start(store, paused);
            store.append(pausedId, UUID.randomUUID(), "control", EventType.STATE_CHANGED,
                    new EventPayload.StateChanged(RunState.RUNNING, RunState.PAUSED), RunState.RUNNING, RunState.PAUSED, now.plusSeconds(2));
            var succeeded = queued(store, session(store));
            succeededId = succeeded.run().id();
            start(store, succeeded);
            finish(store, succeededId, RunState.RUNNING, RunState.SUCCEEDED, now.plusSeconds(2));
        }
        try (var store = new SqliteExecutionStore(database)) {
            assertEquals(3, store.recoverInterrupted(now.plusSeconds(10)).size());
            for (UUID id : interrupted) assertEquals(RunState.PAUSED, store.findRun(id).orElseThrow().run().state());
            assertEquals(ApprovalStatus.EXPIRED, store.findApproval(approvalId).orElseThrow().status());
            assertEquals(RunState.QUEUED, store.findRun(queuedId).orElseThrow().run().state());
            assertEquals(0, store.readEvents(queuedId, 0, 100).lastSequence());
            assertEquals(2, store.readEvents(pausedId, 0, 100).lastSequence());
            assertEquals(2, store.readEvents(succeededId, 0, 100).lastSequence());
            assertEquals(RunState.SUCCEEDED, store.findRun(succeededId).orElseThrow().run().state());
            assertTrue(store.recoverInterrupted(now.plusSeconds(11)).isEmpty());
        }
    }

    @Test
    @Timeout(15)
    void concurrentWritersReceiveUniqueGapFreeCanonicalSequences() throws Exception {
        try (var store = new SqliteExecutionStore(temporary.resolve("parallel.db"));
             var executor = Executors.newFixedThreadPool(4)) {
            var run = queued(store, session(store));
            start(store, run);
            List<Callable<RuntimeEvent>> writes = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                int index = i;
                writes.add(() -> store.append(run.run().id(), UUID.randomUUID(), "stub", EventType.TEXT_DELTA,
                        new EventPayload.TextDelta("message " + index), RunState.RUNNING, RunState.RUNNING, now.plusSeconds(2)));
            }
            for (var result : executor.invokeAll(writes)) result.get(5, TimeUnit.SECONDS);
            var events = store.readEvents(run.run().id(), 0, 100).events();
            assertEquals(LongStream.rangeClosed(1, 17).boxed().toList(), events.stream().map(RuntimeEvent::sequence).toList());
            assertEquals(17, events.stream().map(RuntimeEvent::eventId).distinct().count());
        }
    }

    @Test
    void retryRelationshipAndPaginationAreValidatedWithoutMutatingAttempts() {
        try (var store = new SqliteExecutionStore(temporary.resolve("retry.db"))) {
            Session session = session(store);
            var previous = queued(store, session);
            store.cancelRun(previous.run().id(), now.plusSeconds(1));
            var retry = new ManagedRun(Run.queued(UUID.randomUUID(), session.id(), now.plusSeconds(2)),
                    "retry input", "normal", previous.run().id());
            assertEquals(retry, store.createRun(retry));
            assertNotEquals(previous.run().id(), retry.run().id());
            var otherSession = session(store);
            assertThrows(StoreConflictException.class, () -> store.createRun(new ManagedRun(
                    Run.queued(UUID.randomUUID(), otherSession.id(), now), "invalid", "normal", previous.run().id())));
            assertEquals(List.of(retry), store.listRuns(session.id(), 1, 1));
            assertThrows(IllegalArgumentException.class, () -> store.listProjects(1001, 0));
            assertThrows(IllegalArgumentException.class, () -> store.readEvents(retry.run().id(), -1, 1));
            assertThrows(StoreNotFoundException.class, () -> store.readEvents(UUID.randomUUID(), 0, 1));
        }
    }
}
