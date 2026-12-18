package io.execvori.storage;

import static org.junit.jupiter.api.Assertions.*;

import io.execvori.control.ExecutionService;
import io.execvori.control.RecoveryConflictException;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.Project;
import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.runtime.spi.AgentRuntime;
import io.execvori.runtime.spi.ApprovalHandler;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RunRequest;
import io.execvori.runtime.spi.RuntimeCapability;
import io.execvori.runtime.spi.RuntimeCheckpoint;
import io.execvori.runtime.spi.RuntimeCleanupException;
import io.execvori.runtime.spi.RuntimeDescriptor;
import io.execvori.runtime.spi.RuntimeEvent;
import io.execvori.runtime.spi.RuntimeJournal;
import io.execvori.runtime.spi.RuntimeSession;
import io.execvori.runtime.spi.SessionRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Controlled completion races through the real controller and SQLite journal; no model calls. */
@Timeout(20)
class M5ControlLifecycleTest {
    @TempDir Path directory;
    private static final RuntimeCheckpoint BEFORE = new RuntimeCheckpoint("fixture-v1", "before-response", "Before the pending model request");
    private static final RuntimeCheckpoint AFTER = new RuntimeCheckpoint("fixture-v1", "after-response", "After the late model response");

    @Test
    void shutdownCannotSettleATerminalReceiptAfterItDroppedThePrecedingEvidence() throws Exception {
        LateCompletionRuntime runtime = new LateCompletionRuntime(true);
        try (var store = new SqliteExecutionStore(directory.resolve("terminal-shutdown.db"));
             var service = new ExecutionService(store, 1, List.of(runtime))) {
            Project project = authorizedProject(service, "terminal-shutdown-workspace");
            Session session = service.createSession(project.id(), LateCompletionRuntime.ID);
            UUID runId = service.startRun(session.id(), "Shutdown races with terminal service receipt", "normal").run().id();
            assertTrue(runtime.started.await(5, TimeUnit.SECONDS));
            service.close();
            assertTrue(runtime.completionRefused.get());
            assertEquals(BEFORE, store.findCheckpoint(runId).orElseThrow().checkpoint());
            assertTrue(store.pendingOperation(runId).isPresent());
            assertTrue(store.findWorkspaceGuard(project.id()).isPresent());
            assertEquals(RunState.PAUSED, store.findRun(runId).orElseThrow().run().state());
            assertTrue(store.readEvents(runId, 0, 100).events().stream().noneMatch(e -> e.type() == EventType.RUN_FINISHED));
        }
    }

    @Test
    void shutdownCannotCommitAResumableCheckpointAfterItStoppedAcceptingUsageEvidence() throws Exception {
        LateCompletionRuntime runtime = new LateCompletionRuntime();
        try (var store = new SqliteExecutionStore(directory.resolve("shutdown.db"));
             var service = new ExecutionService(store, 1, List.of(runtime))) {
            Project project = authorizedProject(service, "shutdown-workspace");
            Session session = service.createSession(project.id(), LateCompletionRuntime.ID);
            ManagedRun run = service.startRun(session.id(), "Complete while shutdown races", "normal");
            UUID runId = run.run().id();
            assertTrue(runtime.started.await(5, TimeUnit.SECONDS));
            var saved = store.findCheckpoint(runId).orElseThrow();

            // close marks closing=true before interrupting the worker. The fixture deliberately
            // delivers one late response and tries to commit it after observing that interrupt.
            service.close();

            assertTrue(runtime.lateUsageSent.get());
            assertTrue(runtime.completionRefused.get(), "A dropped usage event cannot be followed by a committed checkpoint");
            assertEquals(saved, store.findCheckpoint(runId).orElseThrow());
            assertEquals(BEFORE, store.findCheckpoint(runId).orElseThrow().checkpoint());
            assertEquals("model-1", store.pendingOperation(runId).orElseThrow().operationId());
            assertEquals(RunState.PAUSED, store.findRun(runId).orElseThrow().run().state());
            assertEquals(runId, store.findWorkspaceGuard(project.id()).orElseThrow().runId());
            var events = store.readEvents(runId, 0, 100).events();
            assertTrue(events.stream().noneMatch(event -> event.type() == EventType.MODEL_USAGE));
            assertTrue(events.stream().noneMatch(event -> event.type() == EventType.RUN_FINISHED));
            assertEquals(1, events.stream().filter(event -> event.type() == EventType.CHECKPOINT_SAVED).count());
        }
    }

    @Test
    void durableCancellationCannotBecomeResumableThroughAnEarlierCooperativePauseRequest() throws Exception {
        LateCompletionRuntime runtime = new LateCompletionRuntime();
        try (var store = new SqliteExecutionStore(directory.resolve("cancel-pause.db"));
             var service = new ExecutionService(store, 1, List.of(runtime))) {
            Project project = authorizedProject(service, "cancel-pause-workspace");
            Session session = service.createSession(project.id(), LateCompletionRuntime.ID);
            UUID runId = service.startRun(session.id(), "Cancel before the pending response commits", "normal").run().id();
            assertTrue(runtime.started.await(5, TimeUnit.SECONDS));
            var saved = store.findCheckpoint(runId).orElseThrow();
            service.pause(runId);
            assertTrue(store.isCheckpointPauseRequested(runId));
            service.cancel(runId);
            assertNotNull(store.findRun(runId).orElseThrow().cancellationRequestedAt());

            // Model completion races with a cancellation already committed after the pause request.
            runtime.release.countDown();
            awaitState(store, runId, RunState.PAUSED);

            assertTrue(runtime.completionRefused.get());
            assertEquals(saved, store.findCheckpoint(runId).orElseThrow());
            assertTrue(store.pendingOperation(runId).isPresent());
            assertTrue(store.findWorkspaceGuard(project.id()).isPresent());
            assertFalse(service.checkpoint(runId).recoverable());
            assertThrows(RecoveryConflictException.class, () -> service.resume(runId, true, "cannot-resume-cancel"));
            assertEquals(1, store.listRuns(session.id(), 10, 0).size());
            var events = store.readEvents(runId, 0, 100).events();
            assertEquals(1, events.stream().filter(event -> event.type() == EventType.CHECKPOINT_PAUSE_REQUESTED).count());
            assertEquals(1, events.stream().filter(event -> event.type() == EventType.CANCELLATION_REQUESTED).count());
            assertTrue(events.stream().noneMatch(event -> event.type() == EventType.RUN_RESUMED));
        }
    }

    private Project authorizedProject(ExecutionService service, String name) throws Exception {
        Path workspace = Files.createDirectory(directory.resolve(name)).toRealPath();
        Project project = service.createProject(name, workspace.toString());
        service.authorizeWorkspace(project.id(), workspace.toString(), true);
        return project;
    }

    private static void awaitState(SqliteExecutionStore store, UUID runId, RunState expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (store.findRun(runId).orElseThrow().run().state() != expected) {
            if (System.nanoTime() >= deadline) fail("Expected " + expected + " but observed " + store.findRun(runId).orElseThrow().run().state());
            Thread.sleep(10);
        }
    }

    /** Intentionally returns a response after cancellation to exercise the controller's durable boundary. */
    private static final class LateCompletionRuntime implements AgentRuntime {
        static final String ID = "checkpoint-fixture";
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicBoolean lateUsageSent = new AtomicBoolean();
        final AtomicBoolean completionRefused = new AtomicBoolean();
        final boolean terminalReceipt;
        LateCompletionRuntime() { this(false); }
        LateCompletionRuntime(boolean terminalReceipt) { this.terminalReceipt = terminalReceipt; }

        @Override public RuntimeDescriptor descriptor() {
            return new RuntimeDescriptor(ID, "Controlled M5 completion race", "1",
                    Set.of(RuntimeCapability.RESUME, RuntimeCapability.WORKSPACE_EXECUTION, RuntimeCapability.CANCELLATION));
        }

        @Override public RuntimeSession resumeSession(SessionRequest request, String checkpoint) { return openSession(request); }

        @Override public RuntimeSession openSession(SessionRequest request) {
            return new RuntimeSession() {
                final Session metadata = new Session(UUID.randomUUID(), request.project().id(), ID, Instant.now());
                @Override public Session session() { return metadata; }
                @Override public Run execute(RunRequest input, Consumer<RuntimeEvent> observer, CancellationToken cancellation) {
                    throw new IllegalStateException("This test requires the durable journal overload");
                }
                @Override public Run execute(RunRequest input, Consumer<RuntimeEvent> observer, CancellationToken cancellation,
                                             ApprovalHandler approvals, RuntimeJournal journal) {
                    journal.save(BEFORE);
                    journal.begin("model-1", "model", "Controlled pending model response");
                    started.countDown();
                    try {
                        if (!release.await(8, TimeUnit.SECONDS)) throw new IllegalStateException("Completion fixture was not released");
                    } catch (InterruptedException closing) {
                        // This fixture represents a provider completion already in progress when
                        // shutdown interrupts execution; it intentionally tries the late callback.
                    }
                    observer.accept(new RuntimeEvent(UUID.randomUUID(), input.runId(), 1, Instant.now(), ID, 1,
                            EventType.MODEL_USAGE, new EventPayload.ModelUsage(1, 10, 20, 30, 30)));
                    lateUsageSent.set(true);
                    try {
                        if (terminalReceipt) journal.finish("model-1", AFTER, new EventPayload.RunFinished(RunState.CANCELED, "Observed stop"));
                        else journal.complete("model-1", AFTER);
                    }
                    catch (RuntimeCleanupException expected) {
                        completionRefused.set(true);
                        throw expected;
                    }
                    throw new IllegalStateException("The raced completion was unexpectedly accepted");
                }
                @Override public void cancel() { release.countDown(); }
                @Override public void close() { }
            };
        }
        @Override public void close() { release.countDown(); }
    }
}
