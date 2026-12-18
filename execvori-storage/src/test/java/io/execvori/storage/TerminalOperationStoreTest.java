package io.execvori.storage;

import static org.junit.jupiter.api.Assertions.*;

import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreException;
import io.execvori.domain.*;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RuntimeCheckpoint;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Actual SQLite transactions for a stopped external runtime, including cancellation and failed commits. */
class TerminalOperationStoreTest {
    @TempDir Path directory;
    private final Instant now = Instant.parse("2026-12-18T09:00:00Z");
    private static final RuntimeCheckpoint BEFORE = new RuntimeCheckpoint("service-v1", "before", "Before submission");
    private static final RuntimeCheckpoint AFTER = new RuntimeCheckpoint("service-v1", "cleanup-confirmed", "Execution stopped");
    private static final EventPayload.RunFinished CANCELED = new EventPayload.RunFinished(RunState.CANCELED, "Service cleanup confirmed");

    @Test void cancellationSettlesOnlyTheMatchingIntentTogetherWithItsTerminalEvent() {
        Path database = directory.resolve("cancel.db");
        Scope scope;
        try (var store = new SqliteExecutionStore(database)) {
            scope = waiting(store);
            store.requestCancellation(scope.run, now.plusSeconds(5));
            assertThrows(StoreConflictException.class, () -> store.completeOperation(scope.run, "service-1", AFTER, now.plusSeconds(6)));
            assertThrows(StoreConflictException.class, () -> store.finishOperation(scope.run, "another-operation", AFTER, CANCELED, now.plusSeconds(6)));
            assertTrue(store.pendingOperation(scope.run).isPresent());
            assertTrue(store.findWorkspaceGuard(scope.session.projectId()).isPresent());

            store.finishOperation(scope.run, "service-1", AFTER, CANCELED, now.plusSeconds(6));
            assertEquals(RunState.CANCELED, store.findRun(scope.run).orElseThrow().run().state());
            assertNotNull(store.findRun(scope.run).orElseThrow().cancellationRequestedAt());
            assertTrue(store.pendingOperation(scope.run).isEmpty());
            assertTrue(store.findWorkspaceGuard(scope.session.projectId()).isEmpty());
            assertEquals(ApprovalStatus.EXPIRED, store.findApproval(scope.approval).orElseThrow().status());
            assertEquals(AFTER, store.findCheckpoint(scope.run).orElseThrow().checkpoint());
            assertEquals(1, store.readEvents(scope.run, 0, 100).events().stream().filter(e -> e.type() == EventType.RUN_FINISHED).count());
            assertThrows(StoreConflictException.class, () -> store.finishOperation(scope.run, "service-1", AFTER, CANCELED, now.plusSeconds(7)));
        }
        try (var store = new SqliteExecutionStore(database)) {
            var checkpoint = store.findCheckpoint(scope.run).orElseThrow();
            var child = new ManagedRun(Run.queued(UUID.randomUUID(), scope.session.id(), now.plusSeconds(20)), "Do not replay", "normal", scope.run);
            Scope settled = scope;
            assertThrows(StoreConflictException.class, () -> store.createResumedRun(child, settled.run, checkpoint.revision(), checkpoint.sha256(), null));
            assertEquals(RunState.CANCELED, store.findRun(scope.run).orElseThrow().run().state());
            assertTrue(store.pendingOperation(scope.run).isEmpty());
        }
    }

    @Test void failedTerminalEventRollsBackCheckpointIntentAndGuardTogether() throws Exception {
        Path database = directory.resolve("rollback.db");
        try (var store = new SqliteExecutionStore(database)) {
            Scope scope = waiting(store);
            store.requestCancellation(scope.run, now.plusSeconds(5));
            var checkpoint = store.findCheckpoint(scope.run).orElseThrow();
            var cursor = store.readEvents(scope.run, 0, 100).lastSequence();
            sql(database, "CREATE TRIGGER refuse_terminal BEFORE INSERT ON events WHEN NEW.type='RUN_FINISHED' BEGIN SELECT RAISE(ABORT,'fixture commit failure'); END");
            assertThrows(StoreException.class, () -> store.finishOperation(scope.run, "service-1", AFTER, CANCELED, now.plusSeconds(6)));
            assertEquals(checkpoint, store.findCheckpoint(scope.run).orElseThrow());
            assertEquals(cursor, store.readEvents(scope.run, 0, 100).lastSequence());
            assertEquals(RunState.WAITING_APPROVAL, store.findRun(scope.run).orElseThrow().run().state());
            assertTrue(store.pendingOperation(scope.run).isPresent());
            assertTrue(store.findWorkspaceGuard(scope.session.projectId()).isPresent());
            assertEquals(ApprovalStatus.PENDING, store.findApproval(scope.approval).orElseThrow().status());
            sql(database, "DROP TRIGGER refuse_terminal");
            store.finishOperation(scope.run, "service-1", AFTER, CANCELED, now.plusSeconds(6));
            assertEquals(RunState.CANCELED, store.findRun(scope.run).orElseThrow().run().state());
        }
    }

    @Test void lateReceiptCannotSettleAnAlreadyPausedUncertainAttempt() {
        try (var store = new SqliteExecutionStore(directory.resolve("paused.db"))) {
            Scope scope = waiting(store);
            store.pauseRun(scope.run, "Lost supervision", now.plusSeconds(5));
            assertThrows(StoreConflictException.class, () -> store.finishOperation(scope.run, "service-1", AFTER, CANCELED, now.plusSeconds(6)));
            assertTrue(store.pendingOperation(scope.run).isPresent());
            assertTrue(store.findWorkspaceGuard(scope.session.projectId()).isPresent());
            assertEquals(BEFORE, store.findCheckpoint(scope.run).orElseThrow().checkpoint());
        }
    }

    private Scope waiting(SqliteExecutionStore store) {
        var project = store.createProject(new Project(UUID.randomUUID(), "Service receipt", directory, now));
        var session = store.createSession(new Session(UUID.randomUUID(), project.id(), "ex-agent-api", now));
        store.saveWorkspaceAuthorization(new WorkspaceAuthorization(project.id(), directory.toString(), true, now));
        UUID run = store.createRun(new ManagedRun(Run.queued(UUID.randomUUID(), session.id(), now), "Reviewed task", "normal", null)).run().id();
        store.claimRun(run, directory.toString(), now.plusSeconds(1));
        store.saveCheckpoint(run, BEFORE, now.plusSeconds(2));
        store.beginOperation(run, "service-1", "exagent", "Submit service task", now.plusSeconds(3));
        UUID approval = UUID.randomUUID();
        store.requestApproval(run, approval, "Exact action", now.plusSeconds(4));
        return new Scope(session, run, approval);
    }

    private record Scope(Session session, UUID run, UUID approval) { }
    private static void sql(Path database, String command) throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database); var statement = connection.createStatement()) {
            statement.execute(command);
        }
    }
}
