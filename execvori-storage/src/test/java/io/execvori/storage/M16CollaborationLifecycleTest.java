package io.execvori.storage;

import static org.junit.jupiter.api.Assertions.*;
import io.execvori.control.ExecutionService;
import io.execvori.control.RecoveryConflictException;
import io.execvori.control.WorkflowPlan;
import io.execvori.control.WorktreeConflictException;
import io.execvori.control.store.StoreConflictException;
import io.execvori.domain.*;
import io.execvori.runtime.spi.*;
import io.execvori.runtime.stub.StubRuntime;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Actual Git worktrees, committed model events, SQLite transactions and runtime cleanup. */
@Timeout(90)
class M16CollaborationLifecycleTest {
    @TempDir Path temporary;

    @Test void completedModelOutputIsAllocatedReviewedAdmittedAtomicallyAndReplayedAcrossRestart() throws Exception {
        Path database = temporary.resolve("planning.db");
        WorkflowPlan plan; UUID workflowId; UUID source;
        try (var store = new SqliteExecutionStore(database);
             var service = new ExecutionService(store, 3, List.of(new StubRuntime(), new PlannerRuntime()))) {
            Fixture fixture = fixture(service, "stub", 3);
            Files.writeString(Path.of(fixture.worktrees().getFirst().workspace()).resolve("operator.txt"), "Do not overwrite");
            var planner = service.createSession(fixture.parent().id(), "native-api");
            source = service.startRun(planner.id(), "Split the requested work", "normal").run().id();
            await(() -> service.run(source).run().state() == RunState.SUCCEEDED && !service.executionActive(source));
            plan = service.previewWorkflowPlan(fixture.parent().id(), source,
                    fixture.worktrees().stream().map(ManagedWorktree::sessionId).toList(), null, 2);
            assertEquals(2, plan.nodes().size());
            assertFalse(plan.nodes().stream().anyMatch(node -> node.sessionId().equals(fixture.worktrees().getFirst().sessionId())));
            assertEquals(List.of("review"), plan.nodes().get(1).dependsOn());
            assertTrue(store.listWorkflows(fixture.parent().id(), 100, 0).isEmpty(), "Review cannot dispatch tasks");
            Workflow graph = service.submitWorkflowPlan(plan, "reviewed-plan"); workflowId = graph.id();
            assertEquals(source, store.findWorkflowPlanSource(workflowId).orElseThrow().sourceRunId());
            assertEquals(plan.sha256(), store.findWorkflowPlanSource(workflowId).orElseThrow().planSha256());
            await(() -> service.workflow(workflowId).state() == Workflow.State.REVIEW_REQUIRED);
            assertEquals(2, service.workflowAttempts(workflowId, 100, 0).size());
            service.authorizeWorkspace(fixture.parent().id(), fixture.root().toString(), false);
            assertEquals(workflowId, service.submitWorkflowPlan(plan, "reviewed-plan").id(), "Replay precedes current grants or runtime probes");
            assertEquals("Do not overwrite", Files.readString(Path.of(fixture.worktrees().getFirst().workspace()).resolve("operator.txt")));
        }
        try (var store = new SqliteExecutionStore(database); var service = new ExecutionService(store, 1)) {
            assertEquals(workflowId, service.submitWorkflowPlan(plan, "reviewed-plan").id(), "Replay also works without the old planner runtime installed");
            assertEquals(source, store.findWorkflowPlanSource(workflowId).orElseThrow().sourceRunId());
            assertEquals(2, store.workflowAttempts(workflowId, 100, 0).size());
            WorkflowPlan changed = new WorkflowPlan(plan.projectId(), plan.sourceRunId(), plan.sourceSha256(), "Changed name",
                    plan.maxConcurrency(), null, plan.nodes(), List.of());
            assertThrows(StoreConflictException.class, () -> service.submitWorkflowPlan(changed, "reviewed-plan"));
        }
    }

    @Test void queuedReassignmentAndFailureTakeoverKeepEveryAttemptAndReopenOnlySuccessfulDependencies() throws Exception {
        Path database = temporary.resolve("takeover.db");
        UUID workflowId, queuedSource, failedSource, replacementTarget;
        try (var store = new SqliteExecutionStore(database); var service = new ExecutionService(store, 2)) {
            Fixture fixture = fixture(service, "stub", 4);
            Workflow graph = service.createWorkflow(fixture.parent().id(), "Reviewed replacements", 1, List.of(
                    new WorkflowNodeInput("first", fixture.worktrees().get(0).sessionId(), "Review first", "approval", List.of()),
                    new WorkflowNodeInput("next", fixture.worktrees().get(1).sessionId(), "Run after first", "normal", List.of("first"))), "graph");
            workflowId = graph.id(); failedSource = graph.nodes().getFirst().runId(); queuedSource = graph.nodes().get(1).runId();
            await(() -> service.run(failedSource).run().state() == RunState.WAITING_APPROVAL);
            replacementTarget = fixture.worktrees().get(2).sessionId();
            Workflow reassigned = service.replaceWorkflowNode(workflowId, "next", queuedSource, replacementTarget, "Reviewed reassignment", "assign");
            UUID next = reassigned.nodes().get(1).runId();
            assertNotEquals(queuedSource, next);
            assertEquals(RunState.CANCELED, service.run(queuedSource).run().state());
            assertEquals(RunState.QUEUED, service.run(next).run().state());
            assertThrows(StoreConflictException.class, () -> service.replaceWorkflowNode(workflowId, "next", queuedSource,
                    fixture.worktrees().get(3).sessionId(), "Stale review", "stale"));
            assertThrows(RecoveryConflictException.class, () -> service.retry(queuedSource));
            assertThrows(RecoveryConflictException.class, () -> service.resume(queuedSource, true, "historical-resume"));
            assertThrows(StoreConflictException.class, () -> service.startRun(fixture.worktrees().get(1).sessionId(), "Detached retry", "normal"));
            Session alias = service.createSession(fixture.worktrees().get(1).projectId(), "stub");
            assertThrows(StoreConflictException.class, () -> service.startRun(alias.id(), "Old workspace still belongs to graph", "normal"));
            service.decide(service.approvals(failedSource).getFirst().id(), false);
            await(() -> service.run(failedSource).run().state() == RunState.FAILED && !service.executionActive(failedSource));
            assertEquals(RunState.QUEUED, service.run(next).run().state());
            Workflow taken = service.replaceWorkflowNode(workflowId, "first", failedSource,
                    fixture.worktrees().get(3).sessionId(), "Reviewed known failure on fresh checkout", "take-over");
            UUID replacement = taken.nodes().getFirst().runId();
            await(() -> service.run(replacement).run().state() == RunState.WAITING_APPROVAL);
            assertEquals(RunState.QUEUED, service.run(next).run().state(), "Takeover creation alone does not satisfy dependencies");
            service.decide(service.approvals(replacement).getFirst().id(), true);
            await(() -> service.workflow(workflowId).state() == Workflow.State.REVIEW_REQUIRED);
            var history = service.workflowAttempts(workflowId, 100, 0);
            assertEquals(4, history.size());
            assertEquals(2, history.stream().filter(WorkflowAttempt::current).count());
            assertEquals(workflowId, store.workflowForRun(queuedSource).orElseThrow());
            assertTrue(store.workflowOwnsSession(fixture.worktrees().get(1).sessionId()));
            assertEquals(workflowId, service.replaceWorkflowNode(workflowId, "next", queuedSource,
                    replacementTarget, "Reviewed reassignment", "assign").id());
        }
        try (var store = new SqliteExecutionStore(database); var service = new ExecutionService(store, 1)) {
            assertEquals(4, service.workflowAttempts(workflowId, 100, 0).size());
            assertEquals(workflowId, service.replaceWorkflowNode(workflowId, "next", queuedSource,
                    replacementTarget, "Reviewed reassignment", "assign").id());
            assertThrows(RecoveryConflictException.class, () -> service.retry(failedSource));
        }
    }

    @Test void terminalFailureStillCannotBeReplacedUntilActualRuntimeCleanupCompletes() throws Exception {
        ClosingFailureRuntime runtime = new ClosingFailureRuntime();
        try (var store = new SqliteExecutionStore(temporary.resolve("cleanup.db"));
             var service = new ExecutionService(store, 2, List.of(runtime))) {
            Fixture fixture = fixture(service, runtime.descriptor().id(), 2);
            Workflow graph = service.createWorkflow(fixture.parent().id(), "Cleanup owns attempt", 1,
                    List.of(new WorkflowNodeInput("task", fixture.worktrees().getFirst().sessionId(), "Task", "normal", List.of())), "cleanup");
            UUID failed = graph.nodes().getFirst().runId();
            assertTrue(runtime.closing.await(10, TimeUnit.SECONDS));
            assertEquals(RunState.FAILED, service.run(failed).run().state());
            assertThrows(StoreConflictException.class, () -> service.replaceWorkflowNode(graph.id(), "task", failed,
                    fixture.worktrees().get(1).sessionId(), "Too early", "early"));
            assertEquals(1, store.workflowAttempts(graph.id(), 100, 0).size());
            runtime.release.countDown();
            await(() -> !service.executionActive(failed));
            Files.writeString(Path.of(fixture.worktrees().get(1).workspace()).resolve("operator.txt"), "Keep");
            assertThrows(WorktreeConflictException.class, () -> service.replaceWorkflowNode(graph.id(), "task", failed,
                    fixture.worktrees().get(1).sessionId(), "Dirty target", "dirty"));
            Files.delete(Path.of(fixture.worktrees().get(1).workspace()).resolve("operator.txt"));
            Workflow changed = service.replaceWorkflowNode(graph.id(), "task", failed,
                    fixture.worktrees().get(1).sessionId(), "Cleanup confirmed and fresh target reviewed", "after-cleanup");
            assertNotEquals(failed, changed.nodes().getFirst().runId());
            await(() -> service.workflow(graph.id()).state() == Workflow.State.REVIEW_REQUIRED);
        } finally { runtime.release.countDown(); }
    }

    @Test void restartPausedAttemptCannotBeTakenOverAndCanceledGraphCannotBeReopened() throws Exception {
        Path database = temporary.resolve("paused.db"); Fixture fixture; Workflow graph;
        try (var store = new SqliteExecutionStore(database); var service = new ExecutionService(store, 1)) {
            fixture = fixture(service, "stub", 2);
        }
        try (var store = new SqliteExecutionStore(database)) {
            Instant now = Instant.now(); ManagedWorktree tree = fixture.worktrees().getFirst();
            Run run = Run.queued(UUID.randomUUID(), tree.sessionId(), now);
            WorkflowNode node = new WorkflowNode("task", tree.sessionId(), tree.projectId(), run.id(), List.of(),
                    tree.workspace(), tree.branch(), tree.baseCommit(), RunState.QUEUED, "stub");
            graph = store.createWorkflow(new Workflow(UUID.randomUUID(), fixture.parent().id(), "Interrupted", 1,
                    Workflow.State.RUNNING, List.of(node), now, now, null), List.of(new ManagedRun(run, "Task", "normal", null)), "paused", "a".repeat(64));
            store.claimRun(run.id(), tree.workspace(), now.plusMillis(1));
        }
        try (var store = new SqliteExecutionStore(database); var service = new ExecutionService(store, 1)) {
            UUID source = graph.nodes().getFirst().runId();
            assertEquals(RunState.PAUSED, service.run(source).run().state());
            assertThrows(StoreConflictException.class, () -> service.replaceWorkflowNode(graph.id(), "task", source,
                    fixture.worktrees().get(1).sessionId(), "Cannot guess the outcome", "paused-takeover"));
            service.cancelWorkflow(graph.id());
            service.reconcileWorkspace(fixture.worktrees().getFirst().projectId(), source, true);
            service.cancelWorkflow(graph.id());
            assertEquals(Workflow.State.CANCELED, service.workflow(graph.id()).state());
            assertThrows(StoreConflictException.class, () -> service.replaceWorkflowNode(graph.id(), "task", source,
                    fixture.worktrees().get(1).sessionId(), "Cannot reopen a canceled graph", "reopen"));
            assertEquals(1, store.workflowAttempts(graph.id(), 100, 0).size());
        }
    }

    @Test void terminalLabelCannotHideAnUnresolvedDurableOperationFromTakeover() throws Exception {
        Path database = temporary.resolve("unresolved.db"); Fixture fixture; Workflow graph;
        try (var store = new SqliteExecutionStore(database); var service = new ExecutionService(store, 1)) {
            fixture = fixture(service, "stub", 2);
        }
        try (var store = new SqliteExecutionStore(database)) {
            Instant now = Instant.now(); ManagedWorktree tree = fixture.worktrees().getFirst();
            Run run = Run.queued(UUID.randomUUID(), tree.sessionId(), now);
            WorkflowNode node = new WorkflowNode("task", tree.sessionId(), tree.projectId(), run.id(), List.of(),
                    tree.workspace(), tree.branch(), tree.baseCommit(), RunState.QUEUED, "stub");
            graph = store.createWorkflow(new Workflow(UUID.randomUUID(), fixture.parent().id(), "Uncertain operation", 1,
                    Workflow.State.RUNNING, List.of(node), now, now, null), List.of(new ManagedRun(run, "Task", "normal", null)), "uncertain", "b".repeat(64));
            store.claimRun(run.id(), tree.workspace(), now.plusMillis(1));
            store.saveCheckpoint(run.id(), new RuntimeCheckpoint("fixture", "before effect", "Unexecuted fixture context"), now.plusMillis(2));
            store.beginOperation(run.id(), "uncertain-effect", "tool", "Outcome was not observed", now.plusMillis(3));
            store.append(run.id(), UUID.randomUUID(), "fixture", EventType.RUN_FINISHED,
                    new EventPayload.RunFinished(RunState.FAILED, "Failure without an operation receipt"), RunState.RUNNING, RunState.FAILED, now.plusMillis(4));
        }
        try (var store = new SqliteExecutionStore(database); var service = new ExecutionService(store, 1)) {
            UUID source = graph.nodes().getFirst().runId();
            assertEquals(RunState.FAILED, service.run(source).run().state());
            assertTrue(store.pendingOperation(source).isPresent());
            assertTrue(store.findWorkspaceGuard(fixture.worktrees().getFirst().projectId()).isEmpty());
            assertThrows(StoreConflictException.class, () -> service.replaceWorkflowNode(graph.id(), "task", source,
                    fixture.worktrees().get(1).sessionId(), "A fresh target cannot authorize replay of an uncertain effect", "refused"));
            assertEquals(1, store.workflowAttempts(graph.id(), 100, 0).size());
        }
    }

    private Fixture fixture(ExecutionService service, String runtime, int count) throws Exception {
        Path root = Files.createDirectory(temporary.resolve("repository")).toRealPath();
        git(root, "init", "--quiet"); Files.writeString(root.resolve("seed.txt"), "base\n");
        git(root, "add", "seed.txt");
        git(root, "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid", "commit", "--quiet", "-m", "base");
        Project parent = service.createProject("Parent", root.toString()); service.authorizeWorkspace(parent.id(), root.toString(), true);
        List<ManagedWorktree> trees = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            ManagedWorktree tree = service.createManagedWorktree(parent.id(), "Agent " + index,
                    temporary.toRealPath().resolve("agent-" + index).toString(), "agent-" + index, "HEAD", runtime);
            service.authorizeWorkspace(tree.projectId(), tree.workspace(), true); trees.add(tree);
        }
        return new Fixture(root, parent, List.copyOf(trees));
    }
    private record Fixture(Path root, Project parent, List<ManagedWorktree> worktrees) { }
    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (!condition.getAsBoolean()) { if (System.nanoTime() > deadline) fail("Durable collaboration condition was not reached"); Thread.sleep(10); }
    }
    private static void git(Path root, String... arguments) throws Exception {
        List<String> command = new ArrayList<>(List.of("git", "-C", root.toString())); command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(10, TimeUnit.SECONDS)); assertEquals(0, process.exitValue(), output);
    }
    private static final class PlannerRuntime implements AgentRuntime {
        @Override public RuntimeDescriptor descriptor() { return new RuntimeDescriptor("native-api", "Loopback planning fixture", "1",
                Set.of(RuntimeCapability.STREAMING_TEXT, RuntimeCapability.WORKSPACE_EXECUTION, RuntimeCapability.CANCELLATION)); }
        @Override public RuntimeSession openSession(SessionRequest request) {
            return new RuntimeSession() {
                final Session metadata = new Session(UUID.randomUUID(), request.project().id(), "native-api", Instant.now());
                @Override public Session session() { return metadata; }
                @Override public Run execute(RunRequest request, Consumer<RuntimeEvent> events, CancellationToken cancellation) {
                    Instant now = Instant.now();
                    events.accept(new RuntimeEvent(UUID.randomUUID(), request.runId(), 1, now, "native-api", 1, EventType.TEXT_DELTA,
                            new EventPayload.TextDelta("{\"name\":\"Generated review\",\"nodes\":[{\"key\":\"review\",\"prompt\":\"Review source\",\"dependsOn\":[]},{\"key\":\"verify\",\"prompt\":\"Verify changes\",\"dependsOn\":[\"review\"]}]}")));
                    events.accept(new RuntimeEvent(UUID.randomUUID(), request.runId(), 2, Instant.now(), "native-api", 1, EventType.RUN_FINISHED,
                            new EventPayload.RunFinished(RunState.SUCCEEDED, "Plan generated")));
                    return new Run(request.runId(), metadata.id(), RunState.SUCCEEDED, now, Instant.now());
                }
                @Override public void cancel() { }
                @Override public void close() { }
            };
        }
        @Override public void close() { }
    }
    private static final class ClosingFailureRuntime implements AgentRuntime {
        final CountDownLatch closing = new CountDownLatch(1), release = new CountDownLatch(1);
        final AtomicInteger attempts = new AtomicInteger();
        @Override public RuntimeDescriptor descriptor() { return new RuntimeDescriptor("closing-fixture", "Cleanup fixture", "1",
                Set.of(RuntimeCapability.WORKSPACE_EXECUTION, RuntimeCapability.CANCELLATION)); }
        @Override public RuntimeSession openSession(SessionRequest request) {
            return new RuntimeSession() {
                final Session metadata = new Session(UUID.randomUUID(), request.project().id(), descriptor().id(), Instant.now());
                boolean first;
                @Override public Session session() { return metadata; }
                @Override public Run execute(RunRequest request, Consumer<RuntimeEvent> events, CancellationToken cancellation) {
                    first = attempts.getAndIncrement() == 0; Instant now = Instant.now(); RunState state = first ? RunState.FAILED : RunState.SUCCEEDED;
                    events.accept(new RuntimeEvent(UUID.randomUUID(), request.runId(), 1, now, descriptor().id(), 1,
                            EventType.RUN_FINISHED, new EventPayload.RunFinished(state, "Observed fixture result")));
                    return new Run(request.runId(), metadata.id(), state, now, Instant.now());
                }
                @Override public void cancel() { release.countDown(); }
                @Override public void close() {
                    if (first) { closing.countDown(); try { release.await(15, TimeUnit.SECONDS); }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); } }
                }
            };
        }
        @Override public void close() { release.countDown(); }
    }
}
