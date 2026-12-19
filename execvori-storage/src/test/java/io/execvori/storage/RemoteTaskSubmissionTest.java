package io.execvori.storage;

import static io.execvori.control.access.RemoteAccessProtocol.*;
import static org.junit.jupiter.api.Assertions.*;

import io.execvori.control.ExecutionService;
import io.execvori.control.WorkspaceAuthorizationException;
import io.execvori.control.access.RemoteAccessException;
import io.execvori.control.access.RemoteAccessService;
import io.execvori.control.engineering.EngineeringProtocol;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreException;
import io.execvori.control.teams.TeamProtocol;
import io.execvori.control.teams.TeamService;
import io.execvori.domain.*;
import io.execvori.runtime.spi.*;
import io.execvori.runtime.stub.StubRuntime;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Real SQLite admission/receipts with controlled runtimes, without a model account. */
@Timeout(25)
class RemoteTaskSubmissionTest {
    @TempDir Path directory;

    @Test void taskCreationRequiresANewCapabilityAndKeepsDeviceScopedReceiptsAcrossRestart() throws Exception {
        Path database = directory.resolve("tasks.db"), workspace = Files.createDirectory(directory.resolve("work"));
        Enrollment creator; UUID sessionId, requestId = UUID.randomUUID(), runId;
        try (var store = new SqliteExecutionStore(database); var executions = new ExecutionService(store, 2)) {
            var access = new RemoteAccessService(store, executions);
            var project = executions.createProject("Remote task project", workspace.toString());
            var session = executions.createSession(project.id(), "stub"); sessionId = session.id();
            var hidden = executions.createProject("Other project", directory.toString());
            var hiddenSession = executions.createSession(hidden.id(), "stub");
            Enrollment viewer = pair(access, project.id(), Role.VIEWER, false);
            Enrollment operator = pair(access, project.id(), Role.OPERATOR, false);
            creator = pair(access, project.id(), Role.OPERATOR, true);
            assertFalse(operator.device().allowTaskCreation()); assertTrue(creator.device().allowTaskCreation());
            assertThrows(IllegalArgumentException.class, () -> pair(access, project.id(), Role.VIEWER, true));
            assertStatus(403, () -> access.startTask(viewer.credential(), session.id(), "Denied", requestId));
            assertStatus(403, () -> access.startTask(operator.credential(), session.id(), "Denied", requestId));
            assertStatus(404, () -> access.startTask(creator.credential(), hiddenSession.id(), "Denied", requestId));
            assertStatus(403, () -> access.startTask(creator.credential(), session.id(), "Needs local authorization", requestId));
            assertTrue(executions.runs(session.id(), 100, 0).isEmpty());
            executions.authorizeWorkspace(project.id(), workspace.toString(), true);

            var receipt = access.startTask(creator.credential(), session.id(), "Create a plan", requestId);
            runId = receipt.attempt().run().id();
            assertEquals("start", receipt.operation()); assertEquals(session.id(), receipt.targetId());
            assertEquals("Create a plan", receipt.prompt()); assertNull(receipt.contextSha256());
            assertEquals(runId, access.startTask(creator.credential(), session.id(), "Create a plan", requestId).attempt().run().id());
            assertThrows(StoreConflictException.class,
                    () -> access.startTask(creator.credential(), session.id(), "Changed input", requestId));
            assertEquals(runId, access.taskReceipt(creator.credential(), "start", session.id(), requestId).attempt().run().id());
            assertFalse(access.taskReceipt(creator.credential(), "start", session.id(), UUID.randomUUID()).found());
            assertEquals(1, executions.runs(session.id(), 100, 0).size());
            Enrollment otherDevice = pair(access, project.id(), Role.OPERATOR, true);
            assertFalse(access.taskReceipt(otherDevice.credential(), "start", session.id(), requestId).found());
            assertStatus(404, () -> access.taskReceipt(creator.credential(), "start", hiddenSession.id(), requestId));
            await(executions, runId, false);
            executions.authorizeWorkspace(project.id(), workspace.toString(), false);
            assertTrue(access.taskReceipt(creator.credential(), "start", session.id(), requestId).found(),
                    "Reading a committed outcome does not grant new workspace execution");
            assertStatus(403, () -> access.startTask(creator.credential(), session.id(), "New denied task", UUID.randomUUID()));
        }
        try (var store = new SqliteExecutionStore(database); var executions = new ExecutionService(store, 1)) {
            var access = new RemoteAccessService(store, executions);
            assertTrue(access.authenticate(creator.credential()).allowTaskCreation());
            assertEquals(runId, access.taskReceipt(creator.credential(), "start", sessionId, requestId).attempt().run().id());
            assertEquals(1, executions.runs(sessionId, 100, 0).size());
            access.revokeDevice(creator.device().id());
            assertStatus(401, () -> access.taskReceipt(creator.credential(), "start", sessionId, requestId));
        }
    }

    @Test void failedOutcomeAuditStillLeavesOneCommittedTaskAndAReadOnlyReceipt() throws Exception {
        Path database = directory.resolve("audit-failure.db"), workspace = Files.createDirectory(directory.resolve("audit-work"));
        try (var store = new SqliteExecutionStore(database); var executions = new ExecutionService(store, 1)) {
            var access = new RemoteAccessService(store, executions);
            var project = executions.createProject("Audit", workspace.toString());
            executions.authorizeWorkspace(project.id(), workspace.toString(), true);
            var session = executions.createSession(project.id(), "stub");
            var creator = pair(access, project.id(), Role.OPERATOR, true);
            UUID requestId = UUID.randomUUID();
            synchronized (store) {
                sql(database, "CREATE TRIGGER fail_task_outcome BEFORE UPDATE ON access_audit WHEN NEW.action='RUN_START' "
                        + "BEGIN SELECT RAISE(ABORT,'controlled audit failure'); END");
            }
            assertThrows(StoreException.class, () -> access.startTask(creator.credential(), session.id(), "Accepted before lost response", requestId));
            var receipt = access.taskReceipt(creator.credential(), "start", session.id(), requestId);
            assertTrue(receipt.found()); assertEquals("Accepted before lost response", receipt.prompt());
            assertEquals(1, executions.runs(session.id(), 100, 0).size());
            var audit = access.audit(100, 0).stream().filter(a -> a.action() == AuditAction.RUN_START).toList();
            assertEquals(1, audit.size()); assertEquals(AuditOutcome.REQUESTED, audit.getFirst().outcome());
            assertNull(audit.getFirst().completedAt());
            synchronized (store) { sql(database, "DROP TRIGGER fail_task_outcome"); }
            assertEquals(receipt.attempt().run().id(), access.taskReceipt(creator.credential(), "start", session.id(), requestId).attempt().run().id());
            assertEquals(audit, access.audit(100, 0).stream().filter(a -> a.action() == AuditAction.RUN_START).toList());
            await(executions, receipt.attempt().run().id(), false);
        }
    }

    @Test void reviewedFollowUpKeepsSourceRuntimeAndRefusesUnsupportedSources() throws Exception {
        Path database = directory.resolve("follow-up.db"), workspace = Files.createDirectory(directory.resolve("conversation"));
        var runtime = new ConversationRuntime();
        Enrollment creator; UUID sourceId, requestId = UUID.randomUUID(), childId, retryId;
        try (var store = new SqliteExecutionStore(database);
             var executions = new ExecutionService(store, 1, List.of(runtime, new StubRuntime()))) {
            var access = new RemoteAccessService(store, executions);
            var project = executions.createProject("Conversation", workspace.toString());
            executions.authorizeWorkspace(project.id(), workspace.toString(), true);
            var session = executions.createSession(project.id(), "native-api");
            creator = pair(access, project.id(), Role.OPERATOR, true);
            sourceId = access.startTask(creator.credential(), session.id(), "Remember sapphire", UUID.randomUUID()).attempt().run().id();
            await(executions, sourceId, true);
            var context = access.followUpContext(creator.credential(), sourceId);
            assertTrue(context.context().contains("Remember sapphire")); assertTrue(context.context().contains("Fixture response"));
            assertThrows(StoreConflictException.class,
                    () -> access.followUpTask(creator.credential(), sourceId, "Continue", "0".repeat(64), requestId));
            var receipt = access.followUpTask(creator.credential(), sourceId, "Continue", context.sha256(), requestId);
            childId = receipt.attempt().run().id();
            assertEquals("native-api", receipt.session().runtimeId()); assertNotEquals(session.id(), receipt.session().id());
            assertEquals(sourceId, receipt.attempt().previousRunId()); assertEquals(context.sha256(), receipt.contextSha256());
            assertEquals("Continue", receipt.prompt());
            var viewer = pair(access, project.id(), Role.VIEWER, false);
            var display = access.conversationContext(viewer.credential(), childId);
            assertEquals("Continue", display.userPrompt()); assertEquals(sourceId, display.sourceRunId());
            assertEquals(context.sha256(), display.contextSha256());
            assertNotEquals(display.userPrompt(), access.run(viewer.credential(), childId).prompt(),
                    "Display metadata must not rewrite the immutable expanded execution input");
            assertStatus(403, () -> access.followUpContext(viewer.credential(), sourceId));
            await(executions, childId, true);
            assertTrue(runtime.lastPrompt.get().contains("Remember sapphire")); assertTrue(runtime.lastPrompt.get().contains("Continue"));
            var retry = executions.retry(childId, "local-follow-up-retry"); retryId = retry.run().id();
            await(executions, retryId, true);
            var retriedDisplay = access.conversationContext(viewer.credential(), retryId);
            assertEquals("Continue", retriedDisplay.userPrompt());
            assertNull(retriedDisplay.sourceRunId()); assertNull(retriedDisplay.contextSha256());
            assertEquals(receipt.attempt().prompt(), access.run(viewer.credential(), retryId).prompt());
            assertEquals(childId, retry.previousRunId());
            assertEquals(childId, access.followUpTask(creator.credential(), sourceId, "Continue", context.sha256(), requestId).attempt().run().id());
            assertThrows(StoreConflictException.class,
                    () -> access.followUpTask(creator.credential(), sourceId, "Changed", context.sha256(), requestId));
            var stubSession = executions.createSession(project.id(), "stub");
            var stub = access.startTask(creator.credential(), stubSession.id(), "Offline demonstration", UUID.randomUUID());
            await(executions, stub.attempt().run().id(), false);
            assertThrows(StoreConflictException.class, () -> access.followUpContext(creator.credential(), stub.attempt().run().id()));
            UUID engineeringSession = engineeringSession(store, project);
            assertStatus(409, () -> access.startTask(creator.credential(), engineeringSession, "Must not bypass engineering", UUID.randomUUID()));
        }
        try (var store = new SqliteExecutionStore(database);
             var executions = new ExecutionService(store, 1, List.of(new ConversationRuntime(), new StubRuntime()))) {
            var access = new RemoteAccessService(store, executions);
            var receipt = access.taskReceipt(creator.credential(), "follow-up", sourceId, requestId);
            assertTrue(receipt.found()); assertEquals(childId, receipt.attempt().run().id()); assertEquals("Continue", receipt.prompt());
            assertEquals("Continue", access.conversationContext(creator.credential(), childId).userPrompt());
            assertEquals("Continue", access.conversationContext(creator.credential(), retryId).userPrompt());
            assertEquals(5, store.listRuns(null, 100, 0).size());
        }
    }

    @Test void conversationDisplayRefusesAmbiguousCyclicOrUnboundedRetryHistory() throws Exception {
        Path database = directory.resolve("conversation-lineage.db");
        try (var store = new SqliteExecutionStore(database); var executions = new ExecutionService(store, 1)) {
            var access = new RemoteAccessService(store, executions);
            var project = executions.createProject("Conversation history", directory.toString());
            var session = executions.createSession(project.id(), "stub");
            var original = executions.startRun(session.id(), "Original user input", "normal");
            await(executions, original.run().id(), false);
            var retry = executions.retry(original.run().id(), "local-retry");
            await(executions, retry.run().id(), false);
            var viewer = pair(access, project.id(), Role.VIEWER, false);
            assertEquals("Original user input", access.conversationContext(viewer.credential(), retry.run().id()).userPrompt());

            synchronized (store) { sql(database, "UPDATE runs SET prompt='Different input' WHERE id='" + retry.run().id() + "'"); }
            assertContextUnavailable(() -> access.conversationContext(viewer.credential(), retry.run().id()));
            synchronized (store) {
                sql(database, "UPDATE runs SET prompt='Original user input' WHERE id='" + retry.run().id() + "'");
                sql(database, "UPDATE runs SET previous_run_id='" + retry.run().id() + "' WHERE id='" + original.run().id() + "'");
            }
            assertContextUnavailable(() -> access.conversationContext(viewer.credential(), retry.run().id()));
            synchronized (store) { sql(database, "UPDATE runs SET previous_run_id=NULL WHERE id='" + original.run().id() + "'"); }

            UUID last = retry.run().id();
            synchronized (store) {
                try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
                     var insert = connection.prepareStatement("INSERT INTO runs(id,session_id,prompt,scenario,state,created_at,updated_at,previous_run_id) VALUES(?,?,'Original user input','normal','SUCCEEDED',?,?,?)")) {
                    for (int i = 0; i < 130; i++) {
                        UUID next = UUID.randomUUID(); String now = Instant.now().toString();
                        insert.setString(1, next.toString()); insert.setString(2, session.id().toString());
                        insert.setString(3, now); insert.setString(4, now); insert.setString(5, last.toString());
                        insert.executeUpdate(); last = next;
                    }
                }
            }
            UUID deepHistory = last;
            assertContextUnavailable(() -> access.conversationContext(viewer.credential(), deepHistory));
        }
    }

    @Test void remoteStubAdmissionRetainsExactGrantAndProtectedPathChecks() throws Exception {
        Path database = directory.resolve("grant-boundaries.db");
        Path workspace = Files.createDirectory(directory.resolve("authorized-work")).toRealPath();
        Path other = Files.createDirectory(directory.resolve("other-work")).toRealPath();
        UUID sessionId, requestId = UUID.randomUUID(); Enrollment creator;
        try (var store = new SqliteExecutionStore(database); var executions = new ExecutionService(store, 1)) {
            var access = new RemoteAccessService(store, executions);
            var project = executions.createProject("Grant boundaries", workspace.toString());
            var session = executions.createSession(project.id(), "stub"); sessionId = session.id();
            creator = pair(access, project.id(), Role.OPERATOR, true);
            assertThrows(WorkspaceAuthorizationException.class,
                    () -> executions.startRunInAuthorizedWorkspace(session.id(), "No local grant", "missing-grant"));
            executions.authorizeWorkspace(project.id(), workspace.toString(), true);
            store.saveWorkspaceAuthorization(new WorkspaceAuthorization(project.id(), other.toString(), true, Instant.now()));
            assertStatus(403, () -> access.startTask(creator.credential(), session.id(), "Changed grant", requestId));
            assertThrows(WorkspaceAuthorizationException.class,
                    () -> executions.startRunInAuthorizedWorkspace(session.id(), "Changed grant", "changed-grant"));
            assertTrue(executions.runs(session.id(), 100, 0).isEmpty());
            assertFalse(access.taskReceipt(creator.credential(), "start", session.id(), requestId).found());
            executions.authorizeWorkspace(project.id(), workspace.toString(), true);
        }
        // A previously approved directory must still be rejected if it becomes protected after restart.
        try (var store = new SqliteExecutionStore(database);
             var executions = new ExecutionService(store, 1, List.of(new StubRuntime()), List.of(workspace))) {
            var access = new RemoteAccessService(store, executions);
            assertStatus(403, () -> access.startTask(creator.credential(), sessionId, "Now protected", requestId));
            assertThrows(WorkspaceAuthorizationException.class,
                    () -> executions.startRunInAuthorizedWorkspace(sessionId, "Now protected", "protected-grant"));
            assertTrue(executions.runs(sessionId, 100, 0).isEmpty());
            assertFalse(access.taskReceipt(creator.credential(), "start", sessionId, requestId).found());
        }
    }

    @Test void workspaceGrantRevokedDuringAdmissionDoesNotCreateEvenAStubTask() throws Exception {
        Path workspace = Files.createDirectory(directory.resolve("revocation-work"));
        CountDownLatch probing = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        var stub = new StubRuntime();
        AgentRuntime runtime = new AgentRuntime() {
            @Override public RuntimeDescriptor descriptor() { return stub.descriptor(); }
            @Override public RuntimeAvailability availability() {
                if (Thread.currentThread().getName().equals("remote-admission-test")) {
                    probing.countDown();
                    try { if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Controlled probe timed out"); }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException(interrupted); }
                }
                return stub.availability();
            }
            @Override public RuntimeSession openSession(SessionRequest request) { return stub.openSession(request); }
            @Override public void close() { stub.close(); }
        };
        try (var store = new SqliteExecutionStore(directory.resolve("revocation.db"));
             var executions = new ExecutionService(store, 1, List.of(runtime))) {
            var access = new RemoteAccessService(store, executions);
            var project = executions.createProject("Revocation race", workspace.toString());
            executions.authorizeWorkspace(project.id(), workspace.toString(), true);
            var session = executions.createSession(project.id(), "stub");
            var creator = pair(access, project.id(), Role.OPERATOR, true);
            UUID requestId = UUID.randomUUID();
            Thread submission = Thread.ofVirtual().name("remote-admission-test").start(() -> {
                try { access.startTask(creator.credential(), session.id(), "Must not be admitted", requestId); }
                catch (Throwable error) { failure.set(error); }
            });
            try {
                assertTrue(probing.await(5, TimeUnit.SECONDS));
                executions.authorizeWorkspace(project.id(), workspace.toString(), false);
            } finally { release.countDown(); }
            submission.join(5000);
            assertFalse(submission.isAlive());
            assertInstanceOf(WorkspaceAuthorizationException.class, failure.get());
            assertTrue(executions.runs(session.id(), 100, 0).isEmpty());
            assertFalse(access.taskReceipt(creator.credential(), "start", session.id(), requestId).found());
        } finally { release.countDown(); }
    }

    @Test void teamInvitationsNeedExplicitCapabilityAndPolicyTighteningPermanentlyRevokesIt() throws Exception {
        Path workspace = Files.createDirectory(directory.resolve("team-work"));
        try (var store = new SqliteExecutionStore(directory.resolve("team.db")); var executions = new ExecutionService(store, 1)) {
            var access = new RemoteAccessService(store, executions);
            var teams = new TeamService(store);
            var project = executions.createProject("Managed", workspace.toString());
            executions.authorizeWorkspace(project.id(), workspace.toString(), true);
            var session = executions.createSession(project.id(), "stub");
            var open = new TeamProtocol.Policy(List.of("stub"), 1, true, 600);
            var team = teams.create("Team", open);
            teams.assignProject(team.id(), project.id(), team.revision());
            var member = teams.createMember(team.id(), teams.team(team.id()).revision(), "Operator", Role.OPERATOR, List.of(project.id()));
            var old = access.pair(access.createTeamInvitation(member.id(), "Old operator", 300, 600).token());
            assertFalse(old.device().allowTaskCreation());
            assertStatus(403, () -> access.startTask(old.credential(), session.id(), "Not granted", UUID.randomUUID()));
            var creator = access.pair(access.createTeamInvitation(member.id(), "Explicit creator", 300, 600, true).token());
            assertTrue(access.authenticate(creator.credential()).allowTaskCreation());
            var task = access.startTask(creator.credential(), session.id(), "Governed task", UUID.randomUUID());
            await(executions, task.attempt().run().id(), false);
            var restricted = new TeamProtocol.Policy(List.of("stub"), 1, false, 600);
            teams.update(team.id(), teams.team(team.id()).revision(), "Team", TeamProtocol.Status.ACTIVE, restricted);
            assertStatus(401, () -> access.authenticate(creator.credential()));
            teams.update(team.id(), teams.team(team.id()).revision(), "Team", TeamProtocol.Status.ACTIVE, open);
            assertStatus(401, () -> access.authenticate(creator.credential()));
        }
    }

    private static Enrollment pair(RemoteAccessService access, UUID project, Role role, boolean allowed) {
        return access.pair(access.createInvitation("Test phone", role, List.of(project), 300, 600, allowed).token());
    }
    private static UUID engineeringSession(SqliteExecutionStore store, Project project) {
        Instant now = Instant.now(); UUID id = UUID.randomUUID();
        var session = new Session(UUID.randomUUID(), project.id(), "engineering", now);
        var run = new ManagedRun(Run.queued(UUID.randomUUID(), session.id(), now), "engineering:" + id, "normal", null);
        // macOS temporary-directory aliases can differ from the canonical path the operator reviewed.
        String reviewedWorkspace = store.findWorkspaceAuthorization(project.id()).orElseThrow().workspace();
        var plan = new EngineeringProtocol.PlanSnapshot("fixture", EngineeringProtocol.Kind.PIPELINE,
                reviewedWorkspace, "1".repeat(64), "2".repeat(40), "3".repeat(64), "immutable fixture plan");
        var execution = new EngineeringProtocol.Execution(id, project.id(), session.id(), run.run().id(), "fixture", "Engineering fixture",
                EngineeringProtocol.Kind.PIPELINE, null, null, plan, RunState.QUEUED, EngineeringProtocol.ExecutionState.QUEUED,
                null, null, null, now);
        store.createEngineeringExecution(execution, session, run, "engineering-fixture", "4".repeat(64));
        return session.id();
    }
    private static void assertStatus(int code, Runnable operation) {
        assertEquals(code, assertThrows(RemoteAccessException.class, operation::run).status());
    }
    private static void assertContextUnavailable(Runnable operation) {
        var error = assertThrows(RemoteAccessException.class, operation::run);
        assertEquals(409, error.status()); assertEquals("REMOTE_CONVERSATION_CONTEXT_UNAVAILABLE", error.code());
    }
    private static void sql(Path database, String sql) throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database); var statement = connection.createStatement()) { statement.execute(sql); }
    }
    private static void await(ExecutionService service, UUID run, boolean conversation) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime() < end) {
            if (service.run(run).run().state() == RunState.SUCCEEDED) {
                try { if (conversation) service.followUpContext(run); return; }
                catch (StoreConflictException cleanup) { }
            }
            Thread.sleep(10);
        }
        fail("Controlled task did not reach an eligible successful state: " + service.run(run));
    }

    private static final class ConversationRuntime implements AgentRuntime {
        final AtomicReference<String> lastPrompt = new AtomicReference<>();
        @Override public RuntimeDescriptor descriptor() {
            return new RuntimeDescriptor("native-api", "Controlled conversation fixture", "1",
                    Set.of(RuntimeCapability.WORKSPACE_EXECUTION, RuntimeCapability.STREAMING_TEXT, RuntimeCapability.CANCELLATION));
        }
        @Override public RuntimeSession openSession(SessionRequest request) {
            return new RuntimeSession() {
                final Session metadata = new Session(UUID.randomUUID(), request.project().id(), descriptor().id(), Instant.now());
                @Override public Session session() { return metadata; }
                @Override public Run execute(RunRequest input, Consumer<RuntimeEvent> observer, CancellationToken cancellation) {
                    lastPrompt.set(input.prompt()); Instant now = Instant.now();
                    observer.accept(new RuntimeEvent(UUID.randomUUID(), input.runId(), 1, now, descriptor().id(), 1,
                            EventType.TEXT_DELTA, new EventPayload.TextDelta("Fixture response")));
                    observer.accept(new RuntimeEvent(UUID.randomUUID(), input.runId(), 2, Instant.now(), descriptor().id(), 1,
                            EventType.RUN_FINISHED, new EventPayload.RunFinished(RunState.SUCCEEDED, "Controlled fixture completed")));
                    return new Run(input.runId(), metadata.id(), RunState.SUCCEEDED, now, Instant.now());
                }
                @Override public void cancel() { }
                @Override public void close() { }
            };
        }
        @Override public void close() { }
    }
}
