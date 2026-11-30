package io.execvori.storage;

import static org.junit.jupiter.api.Assertions.*;

import io.execvori.control.ExecutionService;
import io.execvori.control.WorkspaceAuthorizationException;
import io.execvori.control.store.StoreConflictException;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.Project;
import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.domain.WorkspaceAuthorization;
import io.execvori.domain.WorkspaceExecutionGuard;
import io.execvori.runtime.spi.AgentRuntime;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RunRequest;
import io.execvori.runtime.spi.RuntimeAvailability;
import io.execvori.runtime.spi.RuntimeCapability;
import io.execvori.runtime.spi.RuntimeDescriptor;
import io.execvori.runtime.spi.RuntimeEvent;
import io.execvori.runtime.spi.RuntimeSession;
import io.execvori.runtime.spi.SessionRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Real SQLite/control integration with a controlled Java runtime, not a Codex/model acceptance test. */
@Timeout(20)
class WorkspaceExecutionLifecycleTest {
    @TempDir Path directory;

    @Test
    void closingInterruptsBlockedDispatcherAvailabilityWithoutWaitingForItsProbe() throws Exception {
        CountDownLatch probing = new CountDownLatch(1);
        CountDownLatch releaseProbe = new CountDownLatch(1);
        CountDownLatch probeInterrupted = new CountDownLatch(1);
        CountDownLatch closed = new CountDownLatch(1);
        AtomicBoolean opened = new AtomicBoolean();
        AtomicReference<Throwable> closeFailure = new AtomicReference<>();
        AgentRuntime runtime = new AgentRuntime() {
            @Override
            public RuntimeDescriptor descriptor() {
                return new RuntimeDescriptor("blocked-probe", "Controlled availability probe", "1", Set.of());
            }

            @Override
            public RuntimeAvailability availability() {
                if (Thread.currentThread().getName().startsWith("execvori-dispatch-")) {
                    probing.countDown();
                    try {
                        releaseProbe.await();
                    } catch (InterruptedException interrupted) {
                        probeInterrupted.countDown();
                        Thread.currentThread().interrupt();
                        return new RuntimeAvailability("blocked-probe", false, "1", "Probe interrupted");
                    }
                }
                return AgentRuntime.super.availability();
            }

            @Override
            public RuntimeSession openSession(SessionRequest request) {
                opened.set(true);
                throw new AssertionError("A blocked availability probe must never launch execution");
            }

            @Override
            public void close() { }
        };
        try (var store = new SqliteExecutionStore(directory.resolve("blocked-probe.db"))) {
            ExecutionService service = new ExecutionService(store, 1, List.of(runtime));
            Thread closer = null;
            try {
                Project project = service.createProject("Probe shutdown", directory.toString());
                Session session = service.createSession(project.id(), "blocked-probe");
                ManagedRun queued = service.startRun(session.id(), "must remain queued", "normal");
                assertTrue(probing.await(5, TimeUnit.SECONDS));
                closer = Thread.ofVirtual().name("availability-close-test").start(() -> {
                    try {
                        service.close();
                    } catch (Throwable failure) {
                        closeFailure.set(failure);
                    } finally {
                        closed.countDown();
                    }
                });
                assertTrue(closed.await(5, TimeUnit.SECONDS), "Shutdown must interrupt the probe without waiting for its latch");
                assertTrue(probeInterrupted.await(1, TimeUnit.SECONDS));
                assertNull(closeFailure.get());
                assertFalse(opened.get());
                assertEquals(RunState.QUEUED, store.findRun(queued.run().id()).orElseThrow().run().state());
            } finally {
                releaseProbe.countDown();
                service.close();
                if (closer != null) closer.join(5_000);
            }
        }
    }

    @Test
    void crashGuardSurvivesRestartAndCannotBeBypassedByRevocationOrRetry() throws Exception {
        Path database = directory.resolve("crash-guard.db");
        Path workspace = Files.createDirectory(directory.resolve("guarded")).toRealPath();
        Instant created = Instant.now();
        Project project = new Project(UUID.randomUUID(), "Recovered workspace", workspace, created);
        Session original = new Session(UUID.randomUUID(), project.id(), "controlled", created);
        Session next = new Session(UUID.randomUUID(), project.id(), "controlled", created);
        UUID interrupted = UUID.randomUUID();
        UUID queued = UUID.randomUUID();
        String executable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        Process provider = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", executable).toString(),
                "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                WaitingProvider.class.getName()).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            WorkspaceExecutionGuard expectedGuard;
            try (var store = new SqliteExecutionStore(database)) {
                store.createProject(project);
                store.createSession(original);
                store.createSession(next);
                store.saveWorkspaceAuthorization(new WorkspaceAuthorization(project.id(), workspace.toString(), true, created));
                store.createRun(new ManagedRun(Run.queued(interrupted, original.id(), created), "retry after recovery", "normal", null));
                store.claimRun(interrupted, workspace.toString(), Instant.now());
                store.append(interrupted, UUID.randomUUID(), "controlled", EventType.RUNTIME_STARTED,
                        new EventPayload.RuntimeStarted("fixture", provider.pid(), "fixture-thread", null),
                        RunState.RUNNING, RunState.RUNNING, Instant.now());
                store.createRun(new ManagedRun(Run.queued(queued, next.id(), Instant.now()), "queued before crash", "normal", null));
                expectedGuard = store.findWorkspaceGuard(project.id()).orElseThrow();
            }
            ControlledRuntime runtime = new ControlledRuntime();
            try (var store = new SqliteExecutionStore(database)) {
                assertEquals(List.of(interrupted), store.recoverInterrupted(Instant.now()).stream().map(run -> run.run().id()).toList());
                try (var service = new ExecutionService(store, 2, List.of(runtime))) {
                    assertEquals(RunState.PAUSED, service.run(interrupted).run().state());
                    assertEquals(expectedGuard, service.executionGuard(project.id()));
                    assertTrue(store.queuedRuns(100).isEmpty(), "Retained guard must exclude other sessions in this project");
                    assertThrows(StoreConflictException.class, () -> store.claimRun(queued, workspace.toString(), Instant.now()));
                    assertEquals(RunState.QUEUED, service.run(queued).run().state());
                    assertTrue(runtime.startedPrompts.isEmpty());
                    assertThrows(WorkspaceAuthorizationException.class, () -> service.startRun(next.id(), "bypass", "normal"));
                    assertThrows(WorkspaceAuthorizationException.class, () -> service.retry(interrupted));
                    assertThrows(StoreConflictException.class, () -> service.cancel(interrupted));
                    assertThrows(IllegalArgumentException.class, () -> service.reconcileWorkspace(project.id(), interrupted, false));
                    assertTrue(provider.isAlive(), "The controlled provider must still be running");
                    assertThrows(StoreConflictException.class, () -> service.reconcileWorkspace(project.id(), interrupted, true));

                    service.authorizeWorkspace(project.id(), workspace.toString(), false);
                    Path nested = Files.createDirectory(workspace.resolve("nested"));
                    Project alias = service.createProject("Overlapping alias", nested.toString());
                    assertThrows(StoreConflictException.class, () -> service.authorizeWorkspace(alias.id(), nested.toString(), true));
                    assertThrows(StoreConflictException.class, () -> service.authorizeWorkspace(project.id(), workspace.toString(), true));
                    assertEquals(RunState.CANCELED, service.cancel(queued).run().state());
                    assertEquals(expectedGuard, service.executionGuard(project.id()), "Canceling queued work must not clear another run's guard");

                    provider.getOutputStream().close();
                    assertTrue(provider.waitFor(5, TimeUnit.SECONDS));
                    assertEquals(0, provider.exitValue());
                    assertEquals(expectedGuard, service.reconcileWorkspace(project.id(), interrupted, true));
                    assertNull(service.executionGuard(project.id()));
                    service.authorizeWorkspace(project.id(), workspace.toString(), true);
                    ManagedRun retry = service.retry(interrupted);
                    assertEquals(interrupted, retry.previousRunId());
                    awaitState(service, retry.run().id(), RunState.SUCCEEDED);
                    assertEquals(RunState.PAUSED, service.run(interrupted).run().state());
                    assertNull(service.executionGuard(project.id()), "Confirmed terminal execution releases its own guard");
                }
            }
        } finally {
            provider.getOutputStream().close();
            if (provider.isAlive()) provider.destroyForcibly();
            provider.waitFor(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void grantsRequireConfirmedCanonicalDirectoriesAndRejectOverlappingProjects() throws Exception {
        try (var store = new SqliteExecutionStore(directory.resolve("grants.db"));
             var service = new ExecutionService(store, 2, List.of(new ControlledRuntime()))) {
            Path workspace = Files.createDirectory(directory.resolve("workspace")).toRealPath();
            Path other = Files.createDirectory(directory.resolve("other")).toRealPath();
            Project project = service.createProject("Authorized workspace", workspace.toString());
            Session session = service.createSession(project.id(), "controlled");
            assertFalse(service.workspaceAuthorization(project.id()).authorized());
            assertThrows(WorkspaceAuthorizationException.class,
                    () -> service.startRun(session.id(), "not authorized", "normal"));
            assertThrows(IllegalArgumentException.class,
                    () -> service.authorizeWorkspace(project.id(), other.toString(), true));
            var grant = service.authorizeWorkspace(project.id(), workspace.resolve(".").toString(), true);
            assertEquals(workspace.toString(), grant.workspace());
            assertTrue(grant.authorized());

            Project alias = service.createProject("Same path alias", workspace.toString());
            assertThrows(StoreConflictException.class,
                    () -> service.authorizeWorkspace(alias.id(), workspace.toString(), true));
            Path nestedPath = Files.createDirectory(workspace.resolve("nested"));
            Project nested = service.createProject("Nested path", nestedPath.toString());
            assertThrows(StoreConflictException.class,
                    () -> service.authorizeWorkspace(nested.id(), nestedPath.toString(), true));
            assertFalse(service.workspaceAuthorization(alias.id()).authorized());
            assertFalse(service.workspaceAuthorization(nested.id()).authorized());
            assertTrue(service.runs(null, 100, 0).isEmpty(), "Rejected input must not queue work");
        }
    }

    @Test
    void sameWorkspaceWaitsForConfirmedCleanupWhileAnotherProjectMakesProgress() throws Exception {
        ControlledRuntime runtime = new ControlledRuntime();
        Gate held = runtime.hold("held");
        try (var store = new SqliteExecutionStore(directory.resolve("serialization.db"));
             var service = new ExecutionService(store, 2, List.of(runtime))) {
            Project project = authorizedProject(service, "shared");
            Session first = service.createSession(project.id(), "controlled");
            Session second = service.createSession(project.id(), "controlled");
            ManagedRun running = service.startRun(first.id(), "held", "normal");
            assertTrue(held.started.await(5, TimeUnit.SECONDS));
            ManagedRun queued = service.startRun(second.id(), "next", "normal");
            Project independentProject = authorizedProject(service, "independent");
            Session independent = service.createSession(independentProject.id(), "controlled");
            ManagedRun progress = service.startRun(independent.id(), "independent", "normal");
            awaitState(service, progress.run().id(), RunState.SUCCEEDED);
            assertEquals(RunState.QUEUED, service.run(queued.run().id()).run().state());
            assertFalse(runtime.startedPrompts.contains("next"));

            ManagedRun requested = service.cancel(running.run().id());
            assertTrue(held.cancellationObserved.await(5, TimeUnit.SECONDS));
            assertEquals(RunState.RUNNING, requested.run().state());
            assertNotNull(requested.cancellationRequestedAt());
            assertEquals(RunState.RUNNING, service.run(running.run().id()).run().state());
            assertFalse(service.events(running.run().id(), 0, 100).terminal());
            assertTrue(service.events(running.run().id(), 0, 100).events().stream()
                    .anyMatch(event -> event.type() == EventType.CANCELLATION_REQUESTED));
            assertEquals(RunState.QUEUED, service.run(queued.run().id()).run().state());
            held.cleanupReleased.countDown();
            awaitState(service, running.run().id(), RunState.CANCELED);
            awaitState(service, queued.run().id(), RunState.SUCCEEDED);
            assertTrue(runtime.startedPrompts.contains("next"));
        } finally {
            held.cleanupReleased.countDown();
        }
    }

    @Test
    void revokingGrantRequestsCleanupAndPreventsQueuedWorkspaceExecution() throws Exception {
        ControlledRuntime runtime = new ControlledRuntime();
        Gate held = runtime.hold("held");
        try (var store = new SqliteExecutionStore(directory.resolve("revoke.db"));
             var service = new ExecutionService(store, 2, List.of(runtime))) {
            Project project = authorizedProject(service, "revoked");
            Session first = service.createSession(project.id(), "controlled");
            Session next = service.createSession(project.id(), "controlled");
            ManagedRun running = service.startRun(first.id(), "held", "normal");
            assertTrue(held.started.await(5, TimeUnit.SECONDS));
            ManagedRun queued = service.startRun(next.id(), "must not execute", "normal");
            assertFalse(service.authorizeWorkspace(project.id(), project.workspace().toString(), false).authorized());
            assertTrue(held.cancellationObserved.await(5, TimeUnit.SECONDS));
            assertEquals(RunState.RUNNING, service.run(running.run().id()).run().state());
            assertNotNull(service.run(running.run().id()).cancellationRequestedAt());
            assertThrows(WorkspaceAuthorizationException.class,
                    () -> service.startRun(next.id(), "new unauthorized task", "normal"));
            held.cleanupReleased.countDown();
            awaitState(service, running.run().id(), RunState.CANCELED);
            awaitState(service, queued.run().id(), RunState.FAILED);
            assertFalse(runtime.startedPrompts.contains("must not execute"));
            assertFalse(store.findWorkspaceAuthorization(project.id()).orElseThrow().authorized());
        } finally {
            held.cleanupReleased.countDown();
        }
    }

    private Project authorizedProject(ExecutionService service, String name) throws Exception {
        Path workspace = Files.createDirectory(directory.resolve(name)).toRealPath();
        Project project = service.createProject(name, workspace.toString());
        service.authorizeWorkspace(project.id(), workspace.toString(), true);
        return project;
    }

    private static void awaitState(ExecutionService service, UUID id, RunState expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (service.run(id).run().state() != expected) {
            if (System.nanoTime() >= deadline) {
                fail("Expected " + expected + " but found " + service.run(id).run().state());
            }
            Thread.sleep(10);
        }
    }

    private static final class Gate {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch cancellationObserved = new CountDownLatch(1);
        final CountDownLatch cleanupReleased = new CountDownLatch(1);
    }

    /** An owned Java process with no tools or filesystem work; EOF proves its cleanup. */
    public static final class WaitingProvider {
        public static void main(String[] args) throws Exception {
            while (System.in.read() != -1) { }
        }
    }

    private static final class ControlledRuntime implements AgentRuntime {
        private final Map<String, Gate> held = new ConcurrentHashMap<>();
        private final Set<String> startedPrompts = ConcurrentHashMap.newKeySet();
        private final AtomicBoolean closed = new AtomicBoolean();

        Gate hold(String prompt) {
            Gate gate = new Gate();
            held.put(prompt, gate);
            return gate;
        }

        @Override
        public RuntimeDescriptor descriptor() {
            return new RuntimeDescriptor("controlled", "Java lifecycle fixture", "1",
                    Set.of(RuntimeCapability.WORKSPACE_EXECUTION, RuntimeCapability.CANCELLATION));
        }

        @Override
        public RuntimeSession openSession(SessionRequest request) {
            return new RuntimeSession() {
                private final Session metadata = new Session(UUID.randomUUID(), request.project().id(), "controlled", Instant.now());
                private final AtomicBoolean sessionClosed = new AtomicBoolean();

                @Override
                public Session session() { return metadata; }

                @Override
                public Run execute(RunRequest request, Consumer<RuntimeEvent> observer, CancellationToken cancellation) {
                    Instant now = Instant.now();
                    Run run = Run.queued(request.runId(), metadata.id(), now).transitionTo(RunState.RUNNING, now);
                    startedPrompts.add(request.prompt());
                    Gate gate = held.get(request.prompt());
                    RunState terminal = RunState.SUCCEEDED;
                    if (gate != null) {
                        gate.started.countDown();
                        try {
                            while (!cancellation.isCancellationRequested() && !closed.get() && !sessionClosed.get()) {
                                Thread.sleep(10);
                            }
                            gate.cancellationObserved.countDown();
                            if (!gate.cleanupReleased.await(8, TimeUnit.SECONDS)) {
                                throw new IllegalStateException("Test did not release controlled cleanup");
                            }
                        } catch (InterruptedException exception) {
                            Thread.currentThread().interrupt();
                        }
                        terminal = RunState.CANCELED;
                    }
                    Run result = run.transitionTo(terminal, now);
                    observer.accept(new RuntimeEvent(UUID.randomUUID(), request.runId(), 1, now, "controlled", 1,
                            EventType.RUN_FINISHED, new EventPayload.RunFinished(terminal, "Controlled Java fixture completed.")));
                    return result;
                }

                @Override
                public void cancel() { sessionClosed.set(true); }

                @Override
                public void close() { sessionClosed.set(true); }
            };
        }

        @Override
        public void close() {
            closed.set(true);
            held.values().forEach(gate -> gate.cleanupReleased.countDown());
        }
    }
}
