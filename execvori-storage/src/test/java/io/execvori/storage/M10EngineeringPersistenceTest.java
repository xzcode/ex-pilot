package io.execvori.storage;

import static io.execvori.control.engineering.EngineeringProtocol.*;
import static org.junit.jupiter.api.Assertions.*;

import io.execvori.control.ExecutionService;
import io.execvori.control.RecoveryConflictException;
import io.execvori.control.engineering.EngineeringCatalog;
import io.execvori.control.engineering.EngineeringService;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreNotFoundException;
import io.execvori.control.store.RunOperation;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.Project;
import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.domain.WorkflowNodeInput;
import io.execvori.domain.WorkspaceAuthorization;
import io.execvori.runtime.spi.AgentRuntime;
import io.execvori.runtime.spi.ApprovalHandler;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RunRequest;
import io.execvori.runtime.spi.RuntimeCapability;
import io.execvori.runtime.spi.RuntimeCheckpoint;
import io.execvori.runtime.spi.RuntimeDescriptor;
import io.execvori.runtime.spi.RuntimeEvent;
import io.execvori.runtime.spi.RuntimeJournal;
import io.execvori.runtime.spi.RuntimeSession;
import io.execvori.runtime.spi.SessionRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Real SQLite transaction/recovery and dispatcher authority tests, without provider accounts. */
@Timeout(60)
class M10EngineeringPersistenceTest {
    @TempDir Path temporary;
    private static final String HASH = "a".repeat(64), SOURCE = "b".repeat(64), HEAD = "c".repeat(40);
    private final Instant now = Instant.parse("2026-12-01T00:00:00Z");

    @Test
    void planSessionRunBindingIsAtomicIdempotentAndCannotBeEnteredThroughGenericStorage() {
        try (var store = new SqliteExecutionStore(temporary.resolve("atomic.db"))) {
            Project project = project(store, "source");
            Execution first = queued(store, project, Kind.PIPELINE, null, null, "submission", HASH);
            assertEquals(first, queued(store, project, Kind.PIPELINE, null, null, "submission", HASH));
            assertEquals(1, store.listSessions(project.id(), 100, 0).size());
            assertEquals(1, store.listRuns(null, 100, 0).size());
            assertThrows(StoreConflictException.class, () -> queued(store, project, Kind.PIPELINE, null, null, "submission", SOURCE));
            assertThrows(StoreNotFoundException.class, () -> queued(store, project, Kind.GIT_COMMIT, UUID.randomUUID(), UUID.randomUUID(), "invalid-action", HASH));
            assertEquals(1, store.listSessions(project.id(), 100, 0).size(), "An invalid source rolls back the dedicated session too");
            assertEquals(1, store.listRuns(null, 100, 0).size(), "No orphan queued run can dispatch without its immutable plan");
            assertThrows(StoreConflictException.class, () -> store.createSession(new Session(UUID.randomUUID(), project.id(), RUNTIME_ID, now)));
            assertThrows(StoreConflictException.class, () -> store.createRun(new ManagedRun(Run.queued(UUID.randomUUID(), first.sessionId(), now), "arbitrary command", "normal", null)));
            assertThrows(StoreConflictException.class, () -> store.createRun(new ManagedRun(Run.queued(UUID.randomUUID(), first.sessionId(), now), "engineering:" + first.id(), "normal", first.runId())));
        }
    }

    @Test
    void knownCompletionRequiresEvidenceAndReviewAndActionsBindTheExactAcceptedRevision() throws Exception {
        try (var store = new SqliteExecutionStore(temporary.resolve("review.db"))) {
            Project project = project(store, "review");
            Execution pipeline = queued(store, project, Kind.PIPELINE, null, null, "pipeline", HASH);
            store.claimRun(pipeline.runId(), project.workspace().toString(), now.plusSeconds(1));
            checkpoint(store, pipeline, 2);
            store.beginOperation(pipeline.runId(), "build", "command", "Fixed configured build", now.plusSeconds(3));
            Evidence evidence = evidence(pipeline, "build/test/review exit codes and source evidence", 5);
            assertThrows(StoreConflictException.class, () -> store.saveEngineeringEvidence(evidence));
            store.completeOperation(pipeline.runId(), "build", checkpoint("observed build result"), now.plusSeconds(4));
            assertThrows(StoreConflictException.class, () -> finish(store, pipeline, RunState.SUCCEEDED, 5));
            store.saveEngineeringEvidence(evidence);
            assertEquals(evidence, store.saveEngineeringEvidence(evidence));
            assertThrows(StoreConflictException.class, () -> store.saveEngineeringEvidence(evidence(pipeline, "replacement evidence", 6)));
            finish(store, pipeline, RunState.SUCCEEDED, 6);
            assertEquals(ExecutionState.REVIEW_REQUIRED, store.findExecution(pipeline.id()).orElseThrow().state());
            assertThrows(StoreConflictException.class, () -> store.reviewEngineeringExecution(pipeline.id(), ReviewDecision.ACCEPTED, 0, HASH, "Wrong evidence", now.plusSeconds(7)));
            Review review = store.reviewEngineeringExecution(pipeline.id(), ReviewDecision.ACCEPTED, 0, evidence.sha256(), "Reviewed actual command output and source", now.plusSeconds(7));
            assertEquals(ExecutionState.ACCEPTED, store.findExecution(pipeline.id()).orElseThrow().state());
            assertThrows(StoreConflictException.class, () -> store.reviewEngineeringExecution(pipeline.id(), ReviewDecision.REJECTED, 0, evidence.sha256(), "Stale client", now.plusSeconds(8)));
            Execution action = queued(store, project, Kind.CI, pipeline.id(), review.id(), "ci-action", HASH);
            store.reviewEngineeringExecution(pipeline.id(), ReviewDecision.REJECTED, 1, evidence.sha256(), "Further review found a problem", now.plusSeconds(9));
            assertThrows(StoreConflictException.class, () -> store.claimRun(action.runId(), project.workspace().toString(), now.plusSeconds(10)),
                    "A once-accepted source cannot release a queued action after its review changes");
            assertEquals(2, store.listEngineeringReviews(pipeline.id(), 100, 0).size());
            assertEquals(ReviewDecision.ACCEPTED, store.listEngineeringReviews(pipeline.id(), 100, 0).getLast().decision(), "Prior review stays historical");
        }
    }

    @Test
    void milestoneAcceptanceIsSeparateRevisionCheckedAndBoundToAnAcceptedPipeline() throws Exception {
        try (var store = new SqliteExecutionStore(temporary.resolve("milestone.db"))) {
            Project project = project(store, "milestone");
            Execution pipeline = successful(store, project, "pipeline");
            Milestone proposed = new Milestone(UUID.randomUUID(), project.id(), "M10 acceptance", "Review independently", 0,
                    MilestoneState.OPEN, null, null, now, now);
            Milestone milestone = store.createEngineeringMilestone(proposed, "milestone", HASH);
            assertEquals(milestone, store.createEngineeringMilestone(new Milestone(UUID.randomUUID(), project.id(), proposed.name(), proposed.description(), 0,
                    MilestoneState.OPEN, null, null, now, now), "milestone", HASH));
            assertThrows(StoreConflictException.class, () -> store.createEngineeringMilestone(proposed, "milestone", SOURCE));
            assertThrows(StoreConflictException.class, () -> store.acceptEngineeringMilestone(milestone.id(), pipeline.id(), 0, "Run success alone is insufficient", now.plusSeconds(8)));
            Review review = store.reviewEngineeringExecution(pipeline.id(), ReviewDecision.ACCEPTED, 0, store.findEngineeringEvidence(pipeline.id()).orElseThrow().sha256(), "Inspected all retained proof", now.plusSeconds(9));
            assertEquals(MilestoneState.OPEN, store.findEngineeringMilestone(milestone.id()).orElseThrow().state(), "A pipeline review does not implicitly accept a milestone");
            MilestoneAcceptance accepted = store.acceptEngineeringMilestone(milestone.id(), pipeline.id(), 0, "Milestone checks independently reviewed", now.plusSeconds(10));
            assertEquals(review.id(), accepted.reviewId());
            assertEquals(1, store.findEngineeringMilestone(milestone.id()).orElseThrow().revision());
            assertThrows(StoreConflictException.class, () -> store.acceptEngineeringMilestone(milestone.id(), pipeline.id(), 0, "Uncertain request must inspect revision", now.plusSeconds(11)));
            Project other = project(store, "other");
            Milestone crossProject = store.createEngineeringMilestone(new Milestone(UUID.randomUUID(), other.id(), "Other milestone", "", 0, MilestoneState.OPEN, null, null, now, now), null, HASH);
            assertThrows(StoreConflictException.class, () -> store.acceptEngineeringMilestone(crossProject.id(), pipeline.id(), 0, "Wrong project", now.plusSeconds(11)));
            assertEquals(List.of(accepted), store.listEngineeringMilestoneHistory(milestone.id(), 100, 0));
            store.reviewEngineeringExecution(pipeline.id(), ReviewDecision.REJECTED, 1, pipeline.evidenceSha256(), "New review found a defect", now.plusSeconds(12));
            Milestone stale = store.findEngineeringMilestone(milestone.id()).orElseThrow();
            assertEquals(MilestoneState.REVIEW_REQUIRED, stale.state());
            assertEquals(1, stale.revision(), "A changed pipeline review does not rewrite historical milestone acceptance");
            assertEquals(review.id(), stale.acceptedReviewId());
            store.reviewEngineeringExecution(pipeline.id(), ReviewDecision.ACCEPTED, 2, pipeline.evidenceSha256(), "Later independent review addressed the concern", now.plusSeconds(13));
            assertEquals(MilestoneState.REVIEW_REQUIRED, store.findEngineeringMilestone(milestone.id()).orElseThrow().state(), "Even a new acceptance must be explicitly bound to the milestone");
            store.acceptEngineeringMilestone(milestone.id(), pipeline.id(), 1, "Explicitly accepted the newer review", now.plusSeconds(14));
            assertEquals(MilestoneState.ACCEPTED, store.findEngineeringMilestone(milestone.id()).orElseThrow().state());
            assertEquals(2, store.listEngineeringMilestoneHistory(milestone.id(), 100, 0).size());
        }
    }

    @Test
    void interruptedMutationRetainsItsIntentAcrossRecoveryReconciliationCancellationAndReopen() {
        Path database = temporary.resolve("uncertain.db");
        Execution pipeline;
        Project project;
        try (var store = new SqliteExecutionStore(database)) {
            project = project(store, "uncertain");
            pipeline = queued(store, project, Kind.PIPELINE, null, null, "uncertain", HASH);
            store.claimRun(pipeline.runId(), project.workspace().toString(), now.plusSeconds(1));
            checkpoint(store, pipeline, 2);
            store.beginOperation(pipeline.runId(), "effect", "command", "Effect acknowledgement lost", now.plusSeconds(3));
        }
        try (var store = new SqliteExecutionStore(database)) {
            store.recoverInterrupted(now.plusSeconds(4));
            assertEquals(RunState.PAUSED, store.findRun(pipeline.runId()).orElseThrow().run().state());
            assertTrue(store.findWorkspaceGuard(project.id()).isPresent());
            assertThrows(StoreConflictException.class, () -> store.reconcileWorkspaceGuard(project.id(), pipeline.runId()));
            assertThrows(StoreConflictException.class, () -> store.cancelRun(pipeline.runId(), now.plusSeconds(5)));
            Reconciliation reconciled = store.reconcileEngineeringExecution(pipeline.id(), "Observed stopped process and inspected actual target; do not replay", now.plusSeconds(6));
            assertEquals(pipeline.runId(), reconciled.runId());
            assertTrue(store.findWorkspaceGuard(project.id()).isEmpty());
            assertEquals(RunOperation.Status.STARTED, store.pendingOperation(pipeline.runId()).orElseThrow().status());
            store.cancelRun(pipeline.runId(), now.plusSeconds(7));
        }
        try (var store = new SqliteExecutionStore(database)) {
            assertEquals(RunState.CANCELED, store.findRun(pipeline.runId()).orElseThrow().run().state());
            assertEquals(RunOperation.Status.STARTED, store.pendingOperation(pipeline.runId()).orElseThrow().status());
            assertEquals(1, store.listEngineeringReconciliations(pipeline.id(), 100, 0).size());
            assertTrue(store.queuedRuns(100).isEmpty());
        }
    }

    @Test
    void dispatcherUsesDurableOperationsWithoutResumeAndPausesAnUnexpectedFailureWithoutReplaying() throws Exception {
        Path workspace = Files.createDirectory(temporary.resolve("checkout"));
        git(workspace, "init"); git(workspace, "config", "user.name", "Fixture"); git(workspace, "config", "user.email", "fixture@example.invalid");
        Files.writeString(workspace.resolve("source.txt"), "fixture source\n");
        git(workspace, "add", "source.txt"); git(workspace, "commit", "-m", "fixture source");
        var runtime = new InterruptedRuntime();
        String executable = Path.of(System.getProperty("java.home"), "bin", System.getProperty("os.name").toLowerCase().contains("win") ? "java.exe" : "java").toAbsolutePath().toString();
        List<EngineeringCatalog.Command> commands = List.of("BUILD", "TEST", "REVIEW").stream()
                .map(stage -> new EngineeringCatalog.Command(stage, List.of(executable, "-version"), Set.of(), 10, 8192)).toList();
        EngineeringCatalog catalog = new EngineeringCatalog(true, Map.of("verify", new EngineeringCatalog.Profile("Fixed verification", Kind.PIPELINE, commands, null, null)));
        try (var store = new SqliteExecutionStore(temporary.resolve("dispatcher.db"));
             var executions = new ExecutionService(store, 1, List.of(runtime))) {
            Project project = executions.createProject("Engineering", workspace.toString());
            executions.authorizeWorkspace(project.id(), workspace.toString(), true);
            var engineering = new EngineeringService(store, executions, catalog);
            assertThrows(StoreConflictException.class, () -> executions.createSession(project.id(), RUNTIME_ID));
            Execution submitted = engineering.submit(project.id(), "verify", "Observe interrupted operation", null, "one-submission");
            await(() -> executions.run(submitted.runId()).run().state() == RunState.PAUSED && !executions.executionActive(submitted.runId()));
            assertEquals(1, runtime.starts.get());
            assertTrue(store.pendingOperation(submitted.runId()).isPresent());
            assertTrue(store.findWorkspaceGuard(project.id()).isPresent());
            assertFalse(executions.checkpoint(submitted.runId()).recoverable());
            assertThrows(RecoveryConflictException.class, () -> executions.retry(submitted.runId()));
            assertThrows(RecoveryConflictException.class, () -> executions.resume(submitted.runId(), true, "resume"));
            assertThrows(StoreConflictException.class, () -> executions.startRun(submitted.sessionId(), "replay", "normal"));
            assertThrows(StoreConflictException.class, () -> executions.createWorkflow(project.id(), "Forbidden detached execution", 1,
                    List.of(new WorkflowNodeInput("engineering", submitted.sessionId(), "replay", "normal", List.of())), "graph"));
            assertThrows(StoreConflictException.class, () -> executions.reconcileWorkspace(project.id(), submitted.runId(), true));
            assertThrows(IllegalArgumentException.class, () -> engineering.reconcile(submitted.id(), true, false, "No target observation"));
            engineering.reconcile(submitted.id(), true, true, "No owned process remains; the fixture target was inspected");
            engineering.cancel(submitted.id());
            assertEquals(1, runtime.starts.get(), "Reconciliation and cancellation never submit another attempt");
            assertEquals(submitted.id(), engineering.submit(project.id(), "verify", "Observe interrupted operation", null, "one-submission").id(), "Retrying the same request reads the immutable old execution");
            assertEquals(1, store.listRuns(null, 100, 0).size());
        }
    }

    private Project project(SqliteExecutionStore store, String name) {
        Path workspace = temporary.resolve(name).toAbsolutePath();
        Project project = store.createProject(new Project(UUID.randomUUID(), name, workspace, now));
        store.saveWorkspaceAuthorization(new WorkspaceAuthorization(project.id(), workspace.toString(), true, now));
        return project;
    }
    private Execution queued(SqliteExecutionStore store, Project project, Kind kind, UUID source, UUID review, String key, String fingerprint) {
        UUID id = UUID.randomUUID();
        Session session = new Session(UUID.randomUUID(), project.id(), RUNTIME_ID, now);
        ManagedRun run = new ManagedRun(Run.queued(UUID.randomUUID(), session.id(), now), "engineering:" + id, "normal", null);
        PlanSnapshot snapshot = new PlanSnapshot("fixture", kind, project.workspace().toString(), HASH, HEAD, SOURCE, "immutable-fixture-plan");
        Execution input = new Execution(id, project.id(), session.id(), run.run().id(), "fixture", "Engineering fixture", kind, source, review,
                snapshot, RunState.QUEUED, ExecutionState.QUEUED, null, null, null, now);
        return store.createEngineeringExecution(input, session, run, key, fingerprint);
    }
    private Execution successful(SqliteExecutionStore store, Project project, String key) throws Exception {
        Execution execution = queued(store, project, Kind.PIPELINE, null, null, key, HASH);
        store.claimRun(execution.runId(), project.workspace().toString(), now.plusSeconds(1));
        checkpoint(store, execution, 2);
        store.saveEngineeringEvidence(evidence(execution, "Actual retained fixture verification", 3));
        finish(store, execution, RunState.SUCCEEDED, 4);
        return store.findExecution(execution.id()).orElseThrow();
    }
    private void checkpoint(SqliteExecutionStore store, Execution execution, int seconds) { store.saveCheckpoint(execution.runId(), checkpoint("initial immutable inputs"), now.plusSeconds(seconds)); }
    private static RuntimeCheckpoint checkpoint(String contents) { return new RuntimeCheckpoint("engineering-fixture-v1", contents, "Fixture boundary"); }
    private Evidence evidence(Execution execution, String content, int seconds) throws Exception {
        return new Evidence(execution.id(), HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8))), SOURCE, content, now.plusSeconds(seconds));
    }
    private void finish(SqliteExecutionStore store, Execution execution, RunState next, int seconds) {
        store.append(execution.runId(), UUID.randomUUID(), RUNTIME_ID, EventType.RUN_FINISHED, new EventPayload.RunFinished(next, "Fixture result"),
                RunState.RUNNING, next, now.plusSeconds(seconds));
    }
    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!condition.getAsBoolean()) { if (System.nanoTime() > deadline) fail("Condition did not complete"); Thread.sleep(10); }
    }
    private static void git(Path workspace, String... args) throws Exception {
        var command = new java.util.ArrayList<>(List.of("git", "-C", workspace.toString())); command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(15, TimeUnit.SECONDS)); assertEquals(0, process.exitValue(), output);
    }
    private static final class InterruptedRuntime implements AgentRuntime {
        private final AtomicInteger starts = new AtomicInteger();
        @Override public RuntimeDescriptor descriptor() { return new RuntimeDescriptor(RUNTIME_ID, "Engineering interruption fixture", "fixture",
                Set.of(RuntimeCapability.DURABLE_OPERATIONS, RuntimeCapability.WORKSPACE_EXECUTION, RuntimeCapability.CANCELLATION)); }
        @Override public RuntimeSession openSession(SessionRequest request) {
            return new RuntimeSession() {
                @Override public Session session() { return new Session(UUID.randomUUID(), request.project().id(), RUNTIME_ID, Instant.now()); }
                @Override public Run execute(RunRequest request, Consumer<RuntimeEvent> observer, CancellationToken token) { throw new AssertionError("The dispatcher must inject its durable journal"); }
                @Override public Run execute(RunRequest request, Consumer<RuntimeEvent> observer, CancellationToken token, ApprovalHandler approvals, RuntimeJournal journal) {
                    starts.incrementAndGet(); journal.save(checkpoint("before-effect")); journal.begin("unconfirmed-effect", "command", "Known-started effect with missing acknowledgement");
                    throw new IllegalStateException("Fixture stopped after durable operation intent");
                }
                @Override public void cancel() { }
                @Override public void close() { }
            };
        }
        @Override public void close() { }
    }
}
