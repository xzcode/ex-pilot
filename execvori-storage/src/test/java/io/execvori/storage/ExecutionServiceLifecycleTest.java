package io.execvori.storage;

import static org.junit.jupiter.api.Assertions.*;

import io.execvori.control.ExecutionService;
import io.execvori.control.store.ExecutionStore;
import io.execvori.control.store.StoreConflictException;
import io.execvori.domain.ApprovalStatus;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.Project;
import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import java.nio.file.Path;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.UUID;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

class ExecutionServiceLifecycleTest {
    @TempDir
    Path directory;

    @Test
    @Timeout(15)
    void interruptedShutdownStillJoinsOwnedThreadsAndDoesNotClaimQueuedWork() throws Exception {
        CountDownLatch dispatcherBlocked = new CountDownLatch(1);
        CountDownLatch releaseDispatcher = new CountDownLatch(1);
        CountDownLatch closeReturned = new CountDownLatch(1);
        AtomicBoolean blockNextDiscovery = new AtomicBoolean();
        AtomicBoolean interruptPreserved = new AtomicBoolean();
        Set<Thread> existingThreads = Thread.getAllStackTraces().keySet();
        try (SqliteExecutionStore database = new SqliteExecutionStore(directory.resolve("interrupted-close.db"))) {
            // Every persistence operation uses real SQLite. The proxy only holds queue discovery
            // so returning before dispatcher termination is a deterministic regression failure.
            ExecutionStore coordinated = (ExecutionStore) Proxy.newProxyInstance(
                    ExecutionStore.class.getClassLoader(), new Class<?>[] {ExecutionStore.class},
                    (proxy, method, args) -> {
                        if (method.getName().equals("queuedRuns") && blockNextDiscovery.compareAndSet(true, false)) {
                            dispatcherBlocked.countDown();
                            boolean interrupted = false;
                            while (true) {
                                try {
                                    releaseDispatcher.await();
                                    break;
                                } catch (InterruptedException ignored) {
                                    interrupted = true;
                                }
                            }
                            if (interrupted) Thread.currentThread().interrupt();
                        }
                        try {
                            return method.invoke(database, args);
                        } catch (InvocationTargetException exception) {
                            throw exception.getCause();
                        }
                    });
            try (ExecutionService service = new ExecutionService(coordinated, 2)) {
                Project project = service.createProject("Shutdown integration", directory.toString());
                Session activeSession = service.createSession(project.id(), "stub");
                ManagedRun running = service.startRun(activeSession.id(), "Wait for shutdown", "wait");
                awaitState(service, running.run().id(), RunState.RUNNING);
                blockNextDiscovery.set(true);
                assertTrue(dispatcherBlocked.await(5, TimeUnit.SECONDS));
                Session nextSession = service.createSession(project.id(), "stub");
                ManagedRun queued = service.startRun(nextSession.id(), "Do not claim during shutdown", "normal");
                var ownedThreads = Thread.getAllStackTraces().keySet().stream()
                        .filter(thread -> !existingThreads.contains(thread))
                        .filter(thread -> thread.getName().startsWith("execvori-worker-")
                                || thread.getName().startsWith("execvori-dispatch-"))
                        .toList();
                assertEquals(2, ownedThreads.size());
                Thread closer = new Thread(() -> {
                    Thread.currentThread().interrupt();
                    try {
                        service.close();
                        interruptPreserved.set(Thread.currentThread().isInterrupted());
                    } finally {
                        closeReturned.countDown();
                    }
                }, "interrupted-controller-close");
                closer.start();
                try {
                    assertFalse(closeReturned.await(150, TimeUnit.MILLISECONDS),
                            "Shutdown must join the held dispatcher despite caller interruption");
                } finally {
                    releaseDispatcher.countDown();
                    closer.join(5_000);
                }
                assertFalse(closer.isAlive());
                assertTrue(interruptPreserved.get());
                assertTrue(ownedThreads.stream().noneMatch(Thread::isAlive));
                assertEquals(RunState.PAUSED, database.findRun(running.run().id()).orElseThrow().run().state());
                assertEquals(RunState.QUEUED, database.findRun(queued.run().id()).orElseThrow().run().state());
                assertEquals(0, database.readEvents(queued.run().id(), 0, 100).lastSequence());
            } finally {
                releaseDispatcher.countDown();
            }
        }
    }

    @Test
    void boundsWorkersSerializesSessionsAndStopsCleanly() throws Exception {
        try (SqliteExecutionStore store = new SqliteExecutionStore(directory.resolve("queue.db"))) {
            UUID secondWaitId;
            try (ExecutionService service = new ExecutionService(store, 2)) {
                Project project = service.createProject("Queue integration", directory.toString());
                Session first = service.createSession(project.id(), "stub");
                Session second = service.createSession(project.id(), "stub");
                Session third = service.createSession(project.id(), "stub");
                ManagedRun firstWait = service.startRun(first.id(), "Hold the first worker", "wait");
                awaitState(service, firstWait.run().id(), RunState.RUNNING);
                ManagedRun secondWait = service.startRun(second.id(), "Hold the second worker", "wait");
                secondWaitId = secondWait.run().id();
                awaitState(service, secondWaitId, RunState.RUNNING);
                ManagedRun sameSession = service.startRun(first.id(), "Run after cancellation", "normal");
                ManagedRun anotherSession = service.startRun(third.id(), "Respect the global worker bound", "normal");
                Thread.sleep(250); // More than two dispatch ticks; both permits are occupied.
                assertEquals(RunState.QUEUED, service.run(sameSession.run().id()).run().state());
                assertEquals(RunState.QUEUED, service.run(anotherSession.run().id()).run().state());
                service.cancel(firstWait.run().id());
                awaitState(service, sameSession.run().id(), RunState.SUCCEEDED);
                awaitState(service, anotherSession.run().id(), RunState.SUCCEEDED);
                assertEquals(RunState.CANCELED, service.run(firstWait.run().id()).run().state());
                assertTrue(service.events(firstWait.run().id(), 0, 100).terminal());
            }
            assertEquals(RunState.PAUSED, store.findRun(secondWaitId).orElseThrow().run().state());
        }
    }

    @Test
    void approvalDenialAndRetryKeepDistinctAttempts() throws Exception {
        try (SqliteExecutionStore store = new SqliteExecutionStore(directory.resolve("approval.db"));
             ExecutionService service = new ExecutionService(store, 2)) {
            Project project = service.createProject("Approval integration", directory.toString());
            Session session = service.createSession(project.id(), "stub");
            ManagedRun original = service.startRun(session.id(), "Demonstration only", "approval");
            awaitState(service, original.run().id(), RunState.WAITING_APPROVAL);
            UUID deniedId = service.approvals(original.run().id()).getFirst().id();
            assertEquals(ApprovalStatus.DENIED, service.decide(deniedId, false).status());
            awaitState(service, original.run().id(), RunState.FAILED);
            assertThrows(StoreConflictException.class, () -> service.decide(deniedId, true));
            ManagedRun retried = service.retry(original.run().id());
            assertNotEquals(original.run().id(), retried.run().id());
            assertEquals(original.run().id(), retried.previousRunId());
            awaitState(service, retried.run().id(), RunState.WAITING_APPROVAL);
            UUID approvalId = service.approvals(retried.run().id()).getFirst().id();
            service.decide(approvalId, true);
            awaitState(service, retried.run().id(), RunState.SUCCEEDED);
            assertEquals(ApprovalStatus.APPROVED, service.decide(approvalId, true).status());
            assertEquals(RunState.FAILED, service.run(original.run().id()).run().state());
            var events = service.events(retried.run().id(), 0, 100);
            assertTrue(events.terminal());
            assertEquals(events.lastSequence(), events.events().getLast().sequence());
        }
    }

    @Test
    void startupPausesStartedWorkAndDispatchesPersistedQueue() throws Exception {
        Path database = directory.resolve("recovery.db");
        UUID interruptedId = UUID.randomUUID();
        UUID queuedId = UUID.randomUUID();
        UUID originalEventId = UUID.randomUUID();
        Instant now = Instant.now();
        try (SqliteExecutionStore store = new SqliteExecutionStore(database)) {
            Project project = store.createProject(new Project(UUID.randomUUID(), "Recovery", directory, now));
            Session session = store.createSession(new Session(UUID.randomUUID(), project.id(), "stub", now));
            store.createRun(new ManagedRun(Run.queued(interruptedId, session.id(), now), "Interrupted fixture", "wait", null));
            store.append(interruptedId, originalEventId, "control", EventType.STATE_CHANGED,
                    new EventPayload.StateChanged(RunState.QUEUED, RunState.RUNNING), RunState.QUEUED, RunState.RUNNING, now);
            store.createRun(new ManagedRun(Run.queued(queuedId, session.id(), now), "Not yet started", "normal", null));
        }
        try (SqliteExecutionStore store = new SqliteExecutionStore(database);
             ExecutionService service = new ExecutionService(store, 1)) {
            awaitState(service, queuedId, RunState.SUCCEEDED);
            assertEquals(RunState.PAUSED, service.run(interruptedId).run().state());
            var recovered = service.events(interruptedId, 0, 100).events();
            assertEquals(originalEventId, recovered.getFirst().eventId());
            assertEquals(EventType.STATE_CHANGED, recovered.getLast().type());
            assertEquals(RunState.PAUSED, ((EventPayload.StateChanged) recovered.getLast().payload()).current());
            assertEquals(2, recovered.size());
        }
    }

    private static void awaitState(ExecutionService service, UUID id, RunState expected) throws Exception {
        await(() -> service.run(id).run().state() == expected,
                () -> "Expected " + expected + " but found " + service.run(id).run().state());
    }

    private static void await(Supplier<Boolean> condition, Supplier<String> failure) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.get()) {
            if (System.nanoTime() >= deadline) {
                fail(failure.get());
            }
            Thread.sleep(10);
        }
    }
}
