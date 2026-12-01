package io.execvori.storage;

import static org.junit.jupiter.api.Assertions.*;

import io.execvori.control.ExecutionService;
import io.execvori.control.RecoveryConflictException;
import io.execvori.control.WorkspaceAuthorizationException;
import io.execvori.control.WorktreeConflictException;
import io.execvori.control.store.StoreConflictException;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.ManagedWorktree;
import io.execvori.domain.Project;
import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.domain.Workflow;
import io.execvori.domain.WorkflowNode;
import io.execvori.domain.WorkflowNodeInput;
import io.execvori.runtime.spi.AgentRuntime;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RunRequest;
import io.execvori.runtime.spi.RuntimeCapability;
import io.execvori.runtime.spi.RuntimeDescriptor;
import io.execvori.runtime.spi.RuntimeEvent;
import io.execvori.runtime.spi.RuntimeSession;
import io.execvori.runtime.spi.SessionRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Real Git, SQLite and concurrent workers, with no account or external model endpoint. */
@Timeout(60)
class M7WorkflowLifecycleTest {
    @TempDir Path temporary;

    @Test
    void diamondRunsIndependentNodesTogetherAndOnlyThenDispatchesTheirDependentInItsOwnCheckout() throws Exception {
        ControlledRuntime runtime = new ControlledRuntime();
        try (var store = new SqliteExecutionStore(temporary.resolve("diamond.db"));
             var service = new ExecutionService(store, 3, List.of(runtime))) {
            Fixture fixture = fixture(service, runtime.descriptor().id(), 3);
            Workflow graph = service.createWorkflow(fixture.parent.id(), "Parallel independent changes", 2,
                    List.of(input("a", fixture, 0), input("b", fixture, 1), input("c", fixture, 2, "a", "b")), "diamond");
            await(() -> runtime.started.containsKey("a") && runtime.started.containsKey("b"));
            assertEquals(2, runtime.maximum.get());
            assertEquals(RunState.QUEUED, service.run(graph.nodes().get(2).runId()).run().state());
            assertFalse(runtime.started.containsKey("c"));
            runtime.release("a");
            await(() -> service.run(graph.nodes().getFirst().runId()).run().state() == RunState.SUCCEEDED);
            assertFalse(runtime.started.containsKey("c"), "All dependencies, not merely one, must finish successfully");
            runtime.release("b");
            await(() -> runtime.started.containsKey("c"));
            runtime.release("c");
            await(() -> service.workflow(graph.id()).state() == Workflow.State.REVIEW_REQUIRED);
            assertEquals(2, runtime.maximum.get());
            for (int index = 0; index < 3; index++) {
                Path workspace = Path.of(fixture.worktrees.get(index).workspace());
                assertEquals(graph.nodes().get(index).key(), Files.readString(workspace.resolve("result.txt")));
            }
            assertFalse(Files.exists(fixture.root.resolve("result.txt")), "No node writes the source checkout");
            assertEquals(3, store.listRuns(null, 100, 0).size());
        }
    }

    @Test
    void terminalEventDoesNotReleaseGraphSlotBeforeTheWorkerClosesItsRuntimeSession() throws Exception {
        assertCloseGate(1, false);
    }

    @Test
    void dependencyDoesNotFinishBeforeRuntimeCleanupEvenWhenTheGraphHasAnotherFreeSlot() throws Exception {
        assertCloseGate(2, true);
    }

    private void assertCloseGate(int maxConcurrency, boolean dependency) throws Exception {
        ControlledRuntime runtime = new ControlledRuntime();
        CountDownLatch closing = new CountDownLatch(1), releaseClose = new CountDownLatch(1);
        runtime.closingSignals.put("a", closing);
        runtime.closeGates.put("a", releaseClose);
        try (var store = new SqliteExecutionStore(temporary.resolve("cleanup-slot.db"));
             var service = new ExecutionService(store, 2, List.of(runtime))) {
            Fixture fixture = fixture(service, runtime.descriptor().id(), 2);
            Workflow graph = service.createWorkflow(fixture.parent.id(), "Cleanup still owns its dependency and slot", maxConcurrency,
                    List.of(input("a", fixture, 0), input("b", fixture, 1, dependency ? new String[] { "a" } : new String[0])), "cleanup-slot");
            await(() -> runtime.started.containsKey("a"));
            runtime.release("a");
            assertTrue(closing.await(10, TimeUnit.SECONDS));
            assertEquals(RunState.SUCCEEDED, service.run(graph.nodes().getFirst().runId()).run().state());
            // A complete dispatcher interval passes while only RuntimeSession.close remains active.
            Thread.sleep(250);
            assertFalse(runtime.started.containsKey("b"));
            assertEquals(RunState.QUEUED, service.run(graph.nodes().get(1).runId()).run().state());
            releaseClose.countDown();
            await(() -> runtime.started.containsKey("b"));
            runtime.release("b");
            await(() -> service.workflow(graph.id()).state() == Workflow.State.REVIEW_REQUIRED);
        } finally { releaseClose.countDown(); }
    }

    @Test
    void approvalsConsumeGraphSlotsAndFailureStopsDispatchWithoutStarvingUnrelatedWork() throws Exception {
        try (var store = new SqliteExecutionStore(temporary.resolve("approval.db")); var service = new ExecutionService(store, 3)) {
            Fixture fixture = fixture(service, "stub", 2);
            var inputs = List.of(new WorkflowNodeInput("review", fixture.worktrees.getFirst().sessionId(), "review", "approval", List.of()),
                    input("independent", fixture, 1));
            Workflow graph = service.createWorkflow(fixture.parent.id(), "Approval slot", 1, inputs, "approval");
            UUID first = graph.nodes().getFirst().runId(), other = graph.nodes().get(1).runId();
            await(() -> service.run(first).run().state() == RunState.WAITING_APPROVAL);
            assertEquals(RunState.QUEUED, service.run(other).run().state());
            assertThrows(StoreConflictException.class, () -> store.claimRun(other, graph.nodes().get(1).workspace(), Instant.now()));
            service.decide(service.approvals(first).getFirst().id(), false);
            await(() -> service.workflow(graph.id()).state() == Workflow.State.FAILED);
            assertEquals(RunState.QUEUED, service.run(other).run().state());
            Project unrelated = service.createProject("Unrelated", temporary.resolve("metadata-only").toString());
            Session standalone = service.createSession(unrelated.id(), "stub");
            UUID run = service.startRun(standalone.id(), "Not hidden behind blocked graph entries", "normal").run().id();
            await(() -> service.run(run).run().state() == RunState.SUCCEEDED);
            Workflow canceled = service.cancelWorkflow(graph.id());
            assertEquals(Workflow.State.CANCELED, canceled.state());
            assertEquals(RunState.CANCELED, service.run(other).run().state());
            assertTrue(service.events(other, 0, 100).events().stream().noneMatch(event -> event.payload() instanceof EventPayload.StateChanged changed
                    && changed.current() == RunState.RUNNING));
        }
    }

    @Test
    void slowCleanupInOneGraphDoesNotHideAnotherReadyGraphBehindTheSqlPageLimit() throws Exception {
        ControlledRuntime runtime = new ControlledRuntime();
        CountDownLatch closing = new CountDownLatch(1), releaseClose = new CountDownLatch(1);
        runtime.closingSignals.put("a", closing);
        runtime.closeGates.put("a", releaseClose);
        try (var store = new SqliteExecutionStore(temporary.resolve("cleanup-fairness.db"));
             var service = new ExecutionService(store, 2, List.of(runtime))) {
            Fixture fixture = fixture(service, runtime.descriptor().id(), 3);
            Workflow first = service.createWorkflow(fixture.parent.id(), "Earlier graph owns one slot", 1,
                    List.of(input("a", fixture, 0), input("b", fixture, 1)), "earlier-graph");
            await(() -> runtime.started.containsKey("a"));
            runtime.release("a");
            assertTrue(closing.await(10, TimeUnit.SECONDS));
            // a's terminal state frees its durable run count but its actual worker still
            // owns the graph's only slot. b is older than c and must be excluded before LIMIT 1.
            Workflow second = service.createWorkflow(fixture.parent.id(), "Independent graph uses spare slot", 1,
                    List.of(input("c", fixture, 2)), "independent-graph");
            await(() -> runtime.started.containsKey("c"));
            assertEquals(1, releaseClose.getCount(), "The first worker is still intentionally closing");
            assertFalse(runtime.started.containsKey("b"));
            assertEquals(RunState.QUEUED, service.run(first.nodes().get(1).runId()).run().state());
            runtime.release("c");
            await(() -> service.workflow(second.id()).state() == Workflow.State.REVIEW_REQUIRED);
            releaseClose.countDown();
            await(() -> runtime.started.containsKey("b"));
            runtime.release("b");
            await(() -> service.workflow(first.id()).state() == Workflow.State.REVIEW_REQUIRED);
        } finally { releaseClose.countDown(); }
    }

    @Test
    void malformedGraphsUnauthorizedAndDirtyWorkspacesLeaveNoPartialAttempts() throws Exception {
        try (var store = new SqliteExecutionStore(temporary.resolve("validation.db")); var service = new ExecutionService(store, 1)) {
            Fixture fixture = fixture(service, "stub", 2);
            assertThrows(IllegalArgumentException.class, () -> service.createWorkflow(fixture.parent.id(), "Cycle", 1,
                    List.of(input("a", fixture, 0, "b"), input("b", fixture, 1, "a")), "cycle"));
            assertThrows(IllegalArgumentException.class, () -> service.createWorkflow(fixture.parent.id(), "Unknown dependency", 1,
                    List.of(input("a", fixture, 0, "missing")), "missing"));
            assertThrows(IllegalArgumentException.class, () -> service.createWorkflow(fixture.parent.id(), "Session alias", 1,
                    List.of(input("a", fixture, 0), input("b", fixture, 0)), "duplicate"));
            ManagedWorktree second = fixture.worktrees.get(1);
            service.authorizeWorkspace(second.projectId(), second.workspace(), false);
            assertThrows(WorkspaceAuthorizationException.class, () -> service.createWorkflow(fixture.parent.id(), "No implicit grant", 1,
                    List.of(input("a", fixture, 0), input("b", fixture, 1)), "no-grant"));
            service.authorizeWorkspace(second.projectId(), second.workspace(), true);
            Path local = Path.of(second.workspace()).resolve("local.txt");
            Files.writeString(local, "Keep this user file");
            assertThrows(WorktreeConflictException.class, () -> service.createWorkflow(fixture.parent.id(), "Dirty checkout", 1,
                    List.of(input("a", fixture, 0), input("b", fixture, 1)), "dirty"));
            assertEquals("Keep this user file", Files.readString(local));
            assertTrue(store.listWorkflows(fixture.parent.id(), 100, 0).isEmpty());
            assertTrue(store.listRuns(null, 100, 0).isEmpty());
        }
    }

    @Test
    void concurrentLostResponseReplayCreatesOneGraphAndCannotEscapeItsSessionOrWorkspaceReservations() throws Exception {
        try (var store = new SqliteExecutionStore(temporary.resolve("idempotency.db")); var service = new ExecutionService(store, 2)) {
            Fixture fixture = fixture(service, "stub", 2);
            var inputs = List.of(new WorkflowNodeInput("hold", fixture.worktrees.getFirst().sessionId(), "hold", "approval", List.of()),
                    input("later", fixture, 1, "hold"));
            Workflow first;
            try (var callers = Executors.newFixedThreadPool(2)) {
                var a = callers.submit(() -> service.createWorkflow(fixture.parent.id(), "Same submission", 1, inputs, "stable-key"));
                var b = callers.submit(() -> service.createWorkflow(fixture.parent.id(), "Same submission", 1, inputs, "stable-key"));
                first = a.get(20, TimeUnit.SECONDS);
                assertEquals(first.id(), b.get(20, TimeUnit.SECONDS).id());
            }
            assertEquals(1, store.listWorkflows(fixture.parent.id(), 100, 0).size());
            assertEquals(2, store.listRuns(null, 100, 0).size());
            assertThrows(StoreConflictException.class, () -> service.createWorkflow(fixture.parent.id(), "Changed input", 1, inputs, "stable-key"));
            assertThrows(StoreConflictException.class, () -> service.startRun(fixture.worktrees.get(1).sessionId(), "bypass", "normal"));
            Session extra = service.createSession(fixture.worktrees.get(1).projectId(), "stub");
            assertThrows(StoreConflictException.class, () -> service.startRun(extra.id(), "different session cannot steal reserved checkout", "normal"));
            assertThrows(WorktreeConflictException.class, () -> service.createWorkflow(fixture.parent.id(), "Second owner", 1, inputs, "other-key"));
            assertThrows(RecoveryConflictException.class, () -> service.retry(first.nodes().getFirst().runId()));
            assertThrows(RecoveryConflictException.class, () -> service.resume(first.nodes().getFirst().runId(), true, "no-detached-resume"));
            service.cancelWorkflow(first.id());
            assertEquals(first.id(), service.createWorkflow(fixture.parent.id(), "Same submission", 1, inputs, "stable-key").id());
        }
    }

    @Test
    void cancellationFreezesSuccessorsBeforeRunningNodeCleanupAndRecordsOnlyOneAttemptPerNode() throws Exception {
        ControlledRuntime runtime = new ControlledRuntime();
        try (var store = new SqliteExecutionStore(temporary.resolve("cancel.db")); var service = new ExecutionService(store, 2, List.of(runtime))) {
            Fixture fixture = fixture(service, runtime.descriptor().id(), 2);
            Workflow graph = service.createWorkflow(fixture.parent.id(), "Cancel graph", 2,
                    List.of(input("a", fixture, 0), input("b", fixture, 1, "a")), "cancel");
            await(() -> runtime.started.containsKey("a"));
            service.cancelWorkflow(graph.id());
            assertEquals(RunState.CANCELED, service.run(graph.nodes().get(1).runId()).run().state());
            await(() -> service.workflow(graph.id()).state() == Workflow.State.CANCELED);
            assertFalse(runtime.started.containsKey("b"));
            assertTrue(store.findWorkspaceGuard(graph.nodes().getFirst().projectId()).isEmpty());
            assertEquals(2, store.listRuns(null, 100, 0).size());
            assertEquals(Workflow.State.CANCELED, service.cancelWorkflow(graph.id()).state());
        }
    }

    @Test
    void completedNodeWorkspaceRemainsReservedAgainstASeparateProjectAliasUntilItsWholeGraphEnds() throws Exception {
        ControlledRuntime runtime = new ControlledRuntime();
        try (var store = new SqliteExecutionStore(temporary.resolve("alias.db"));
             var service = new ExecutionService(store, 3, List.of(runtime))) {
            Fixture fixture = fixture(service, runtime.descriptor().id(), 2);
            Workflow graph = service.createWorkflow(fixture.parent.id(), "Keep finished node isolated", 2,
                    List.of(input("a", fixture, 0), input("b", fixture, 1)), "alias");
            await(() -> runtime.started.containsKey("a") && runtime.started.containsKey("b"));
            runtime.release("a");
            WorkflowNode finished = graph.nodes().getFirst();
            await(() -> service.run(finished.runId()).run().state() == RunState.SUCCEEDED);
            assertTrue(store.findWorkspaceGuard(finished.projectId()).isEmpty());
            service.authorizeWorkspace(finished.projectId(), finished.workspace(), false);
            Project alias = service.createProject("Same checkout under a different project", finished.workspace());
            Session aliasSession = service.createSession(alias.id(), runtime.descriptor().id());
            assertThrows(StoreConflictException.class, () -> service.authorizeWorkspace(alias.id(), finished.workspace(), true));
            assertThrows(StoreConflictException.class, () -> store.createRun(new ManagedRun(
                    Run.queued(UUID.randomUUID(), aliasSession.id(), Instant.now()), "attempt alias bypass", "normal", null)));
            assertEquals("a", Files.readString(Path.of(finished.workspace()).resolve("result.txt")));
            // Reauthorizing the original node project remains possible; alias protection must
            // not make a deliberately revoked graph impossible to inspect or reconcile.
            assertTrue(service.authorizeWorkspace(finished.projectId(), finished.workspace(), true).authorized());
            service.authorizeWorkspace(finished.projectId(), finished.workspace(), false);
            service.cancelWorkflow(graph.id());
            await(() -> service.workflow(graph.id()).state() == Workflow.State.CANCELED);
            assertTrue(service.authorizeWorkspace(alias.id(), finished.workspace(), true).authorized());
        }
    }

    @Test
    void restartPausesAnUncertainNodeAndNeverReplaysOrDispatchesItsSuccessor() throws Exception {
        Path database = temporary.resolve("restart.db");
        Fixture fixture;
        Workflow graph;
        try (var store = new SqliteExecutionStore(database); var service = new ExecutionService(store, 1)) {
            fixture = fixture(service, "stub", 2);
        }
        try (var store = new SqliteExecutionStore(database)) {
            Instant now = Instant.now();
            List<WorkflowNode> nodes = new ArrayList<>();
            List<ManagedRun> runs = new ArrayList<>();
            for (int index = 0; index < 2; index++) {
                ManagedWorktree worktree = fixture.worktrees.get(index);
                Run run = Run.queued(UUID.randomUUID(), worktree.sessionId(), now);
                nodes.add(new WorkflowNode(index == 0 ? "a" : "b", worktree.sessionId(), worktree.projectId(), run.id(),
                        index == 0 ? List.of() : List.of("a"), worktree.workspace(), worktree.branch(), worktree.baseCommit(), RunState.QUEUED, "stub"));
                runs.add(new ManagedRun(run, "lost process", "normal", null));
            }
            graph = store.createWorkflow(new Workflow(UUID.randomUUID(), fixture.parent.id(), "Interrupted", 1, Workflow.State.RUNNING,
                    nodes, now, now, null), runs, "restart", "a".repeat(64));
            store.claimRun(graph.nodes().getFirst().runId(), graph.nodes().getFirst().workspace(), now.plusMillis(1));
        }
        try (var store = new SqliteExecutionStore(database); var service = new ExecutionService(store, 2)) {
            UUID first = graph.nodes().getFirst().runId(), second = graph.nodes().get(1).runId();
            assertEquals(Workflow.State.PAUSED, service.workflow(graph.id()).state());
            assertEquals(RunState.PAUSED, service.run(first).run().state());
            assertEquals(RunState.QUEUED, service.run(second).run().state());
            assertTrue(store.queuedRuns(10).isEmpty());
            assertEquals(graph.id(), store.findIdempotentWorkflow(fixture.parent.id(), "restart", "a".repeat(64)).orElseThrow().id());
            assertThrows(StoreConflictException.class, () -> service.cancel(first));
            assertEquals(Workflow.State.CANCELING, service.cancelWorkflow(graph.id()).state());
            assertTrue(store.findWorkspaceGuard(graph.nodes().getFirst().projectId()).isPresent());
            service.reconcileWorkspace(graph.nodes().getFirst().projectId(), first, true);
            assertEquals(Workflow.State.CANCELED, service.cancelWorkflow(graph.id()).state());
            assertEquals(RunState.CANCELED, service.run(second).run().state());
            assertEquals(2, store.listRuns(null, 100, 0).size());
        }
    }

    @Test
    void evidenceIsChecksummedAppendOnlyAndRequiresEndedIdleAuthorizedWorkspaces() throws Exception {
        try (var store = new SqliteExecutionStore(temporary.resolve("evidence.db")); var service = new ExecutionService(store, 1)) {
            Fixture fixture = fixture(service, "stub", 1);
            Workflow graph = service.createWorkflow(fixture.parent.id(), "Evidence", 1,
                    List.of(new WorkflowNodeInput("a", fixture.worktrees.getFirst().sessionId(), "approval", "approval", List.of())), "evidence");
            assertThrows(StoreConflictException.class, () -> service.withWorkflowEvidence(graph.id(), ignored -> "too early"));
            assertThrows(StoreConflictException.class, () -> store.saveWorkflowEvidence(graph.id(), "early", hash("early"), Instant.now()));
            service.cancelWorkflow(graph.id());
            await(() -> store.findWorkspaceGuard(graph.nodes().getFirst().projectId()).isEmpty());
            // The owner may still be unwinding a denied approval after the terminal event.
            await(() -> {
                try { return service.withWorkflowEvidence(graph.id(), ignored -> true); }
                catch (WorktreeConflictException busy) { return false; }
            });
            Instant firstTime = Instant.parse("2026-12-01T00:00:00.120Z");
            service.withWorkflowEvidence(graph.id(), ignored -> store.saveWorkflowEvidence(graph.id(), "first report", hash("first report"), firstTime));
            store.saveWorkflowEvidence(graph.id(), "second report", hash("second report"), firstTime.plusMillis(3));
            // An earlier observation can finish persistence after a later one. Latest means
            // captured time, including mixed fractional precision, rather than insertion order.
            store.saveWorkflowEvidence(graph.id(), "late persistence", hash("late persistence"), firstTime.plusMillis(1));
            assertEquals("second report", store.findWorkflowEvidence(graph.id()).orElseThrow().content());
            assertEquals(3, store.listWorkflowEvidence(graph.id(), 100, 0).size());
            assertEquals(firstTime, store.saveWorkflowEvidence(graph.id(), "first report", hash("first report"), firstTime.plusSeconds(1)).createdAt());
            assertEquals(3, store.listWorkflowEvidence(graph.id(), 100, 0).size());
            assertThrows(IllegalArgumentException.class, () -> store.saveWorkflowEvidence(graph.id(), "tampered", hash("first report"), Instant.now()));
            service.authorizeWorkspace(fixture.worktrees.getFirst().projectId(), fixture.worktrees.getFirst().workspace(), false);
            assertThrows(WorkspaceAuthorizationException.class, () -> service.withWorkflowEvidence(graph.id(), ignored -> "revoked"));
        }
    }

    private Fixture fixture(ExecutionService service, String runtime, int count) throws Exception {
        Path root = Files.createDirectory(temporary.resolve("repository")).toRealPath();
        git(root, "init", "--quiet");
        Files.writeString(root.resolve("source.txt"), "seed\n");
        git(root, "add", "source.txt");
        git(root, "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid", "commit", "--quiet", "-m", "seed");
        Project parent = service.createProject("Parent", root.toString());
        service.authorizeWorkspace(parent.id(), root.toString(), true);
        List<ManagedWorktree> worktrees = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            ManagedWorktree worktree = service.createManagedWorktree(parent.id(), "Node " + index,
                    temporary.toRealPath().resolve("node " + index).toString(), "node-" + index, "HEAD", runtime);
            service.authorizeWorkspace(worktree.projectId(), worktree.workspace(), true);
            worktrees.add(worktree);
        }
        return new Fixture(root, parent, List.copyOf(worktrees));
    }

    private static WorkflowNodeInput input(String key, Fixture fixture, int index, String... dependencies) {
        return new WorkflowNodeInput(key, fixture.worktrees.get(index).sessionId(), key, "normal", List.of(dependencies));
    }

    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) fail("The expected durable lifecycle condition was not reached");
            Thread.sleep(10);
        }
    }

    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception impossible) { throw new AssertionError(impossible); }
    }

    private static String git(Path root, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of("git", "-C", root.toString())); command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(10, TimeUnit.SECONDS));
        assertEquals(0, process.exitValue(), output);
        return output;
    }

    private record Fixture(Path root, Project parent, List<ManagedWorktree> worktrees) { }

    private static final class ControlledRuntime implements AgentRuntime {
        final ConcurrentHashMap<String, Boolean> started = new ConcurrentHashMap<>();
        final ConcurrentHashMap<String, CountDownLatch> gates = new ConcurrentHashMap<>();
        final ConcurrentHashMap<String, CountDownLatch> closingSignals = new ConcurrentHashMap<>(), closeGates = new ConcurrentHashMap<>();
        final AtomicInteger current = new AtomicInteger(), maximum = new AtomicInteger();
        @Override public RuntimeDescriptor descriptor() {
            return new RuntimeDescriptor("workflow-fixture", "Controlled workflow fixture", "1",
                    Set.of(RuntimeCapability.WORKSPACE_EXECUTION, RuntimeCapability.CANCELLATION));
        }
        void release(String prompt) { gates.computeIfAbsent(prompt, ignored -> new CountDownLatch(1)).countDown(); }
        @Override public void close() { }
        @Override public RuntimeSession openSession(SessionRequest request) {
            return new RuntimeSession() {
                final Session session = new Session(UUID.randomUUID(), request.project().id(), descriptor().id(), Instant.now());
                String lastPrompt;
                @Override public Session session() { return session; }
                @Override public Run execute(RunRequest input, Consumer<RuntimeEvent> observer, CancellationToken cancellation) {
                    Instant start = Instant.now();
                    lastPrompt = input.prompt();
                    int count = current.incrementAndGet(); maximum.accumulateAndGet(count, Math::max);
                    try {
                        Files.writeString(request.project().workspace().resolve("result.txt"), input.prompt());
                        started.put(input.prompt(), true);
                        CountDownLatch gate = gates.computeIfAbsent(input.prompt(), ignored -> new CountDownLatch(1));
                        while (!cancellation.isCancellationRequested() && !gate.await(10, TimeUnit.MILLISECONDS)) { }
                        RunState state = cancellation.isCancellationRequested() ? RunState.CANCELED : RunState.SUCCEEDED;
                        observer.accept(new RuntimeEvent(UUID.randomUUID(), input.runId(), 1, Instant.now(), descriptor().id(), 1,
                                EventType.RUN_FINISHED, new EventPayload.RunFinished(state, "Controlled result")));
                        return new Run(input.runId(), session.id(), state, start, Instant.now());
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return new Run(input.runId(), session.id(), RunState.CANCELED, start, Instant.now());
                    } catch (java.io.IOException failure) {
                        throw new IllegalStateException(failure);
                    } finally { current.decrementAndGet(); }
                }
                @Override public void cancel() { }
                @Override public void close() {
                    if (lastPrompt == null) return;
                    CountDownLatch signal = closingSignals.get(lastPrompt), gate = closeGates.get(lastPrompt);
                    if (signal != null) signal.countDown();
                    if (gate != null) {
                        try { gate.await(10, TimeUnit.SECONDS); }
                        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                    }
                }
            };
        }
    }
}
