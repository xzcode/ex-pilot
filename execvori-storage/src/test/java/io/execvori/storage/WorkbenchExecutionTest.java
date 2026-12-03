package io.execvori.storage;

import static org.junit.jupiter.api.Assertions.*;

import io.execvori.control.ExecutionService;
import io.execvori.control.RecoveryConflictException;
import io.execvori.control.store.IdempotencyRequest;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.workbench.ProfileRuntime;
import io.execvori.domain.*;
import io.execvori.runtime.spi.*;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(25)
class WorkbenchExecutionTest {
    @TempDir Path directory;

    @Test
    void protectedConfigurationDirectoryBlocksBroadNestedAndPersistedLegacyGrantsWhileSeparateWorkspacesRun() throws Exception {
        Path privateDirectory = Files.createDirectory(directory.resolve("private-workbench")).toRealPath();
        Path nested = Files.createDirectory(privateDirectory.resolve("child")).toRealPath();
        Path ordinary = Files.createDirectory(directory.resolve("ordinary-workspace")).toRealPath();
        Path broad = directory.toRealPath();
        try (var store = new SqliteExecutionStore(directory.resolve("protected.db"))) {
            var oldProject = store.createProject(new Project(UUID.randomUUID(), "Previously authorized broad directory", broad, Instant.now()));
            store.saveWorkspaceAuthorization(new WorkspaceAuthorization(oldProject.id(), broad.toString(), true, Instant.now()));
            var oldSession = store.createSession(new Session(UUID.randomUUID(), oldProject.id(), "native-api", Instant.now()));
            try (var service = new ExecutionService(store, 1, List.of(new FakeRuntime()), List.of(privateDirectory))) {
                assertThrows(io.execvori.control.WorkspaceAuthorizationException.class,
                        () -> service.authorizeWorkspace(oldProject.id(), broad.toString(), true));
                assertThrows(io.execvori.control.WorkspaceAuthorizationException.class,
                        () -> service.startRun(oldSession.id(), "Must not expose configuration", "normal"));
                assertThrows(io.execvori.control.WorkspaceAuthorizationException.class,
                        () -> service.runtimeContext(oldProject.id(), "native-api"));
                var inside = service.createProject("Nested private directory", nested.toString());
                assertThrows(io.execvori.control.WorkspaceAuthorizationException.class,
                        () -> service.authorizeWorkspace(inside.id(), nested.toString(), true));
                // Retire the broad legacy grant before authorizing a different project inside its old scope.
                assertFalse(service.authorizeWorkspace(oldProject.id(), broad.toString(), false).authorized());
                var separate = project(service, ordinary);
                var session = service.createSession(separate.id(), "native-api");
                var run = service.startRun(session.id(), "Allowed ordinary workspace", "normal");
                await(service, run.run().id(), RunState.SUCCEEDED);
            }
        }
    }

    @Test
    void configurationPublicationKeepsBoundAttemptsAndRejectsBusyRevocationBeforeDurableCommit() throws Exception {
        Path workspace = Files.createDirectory(directory.resolve("work")).toRealPath();
        FakeRuntime original = new FakeRuntime();
        original.release = new CountDownLatch(1);
        ProfileRuntime saved = profile("old", "old-model", ProfileRuntime.Policy.ASK, "Use the old template", original, true, true);
        try (var store = new SqliteExecutionStore(directory.resolve("config.db"));
             var service = new ExecutionService(store, 1, List.of(saved))) {
            Project project = project(service, workspace);
            Session session = service.createSession(project.id(), saved.binding().runtimeId());
            ManagedRun run = service.startRun(session.id(), "first task", "normal");
            assertTrue(original.entered.await(4, TimeUnit.SECONDS));
            AtomicBoolean persisted = new AtomicBoolean();
            ProfileRuntime disabled = new ProfileRuntime(saved.binding(), new FakeRuntime(), false, false);
            assertThrows(StoreConflictException.class, () -> service.syncWorkbenchRuntimes(List.of(disabled), () -> persisted.set(true)));
            assertFalse(persisted.get()); assertTrue(saved.enabled());

            FakeRuntime newer = new FakeRuntime();
            ProfileRuntime current = profile("new", "new-model", ProfileRuntime.Policy.ASK, "Use the new template", newer, true, true);
            service.syncWorkbenchRuntimes(List.of(new ProfileRuntime(saved.binding(), new FakeRuntime(), false, true), current),
                    () -> persisted.set(true));
            assertTrue(persisted.get());
            assertFalse(saved.selectable());
            assertThrows(StoreConflictException.class, () -> service.createSession(project.id(), saved.binding().runtimeId()));
            assertEquals(List.of(current.binding().runtimeId()), service.runtimes().stream().map(RuntimeDescriptor::id).toList());
            original.release.countDown();
            await(service, run.run().id(), RunState.SUCCEEDED);
            assertTrue(original.prompt.get().contains("Use the old template"));
            assertFalse(original.prompt.get().contains("Use the new template"));

            ManagedRun again = service.startRun(session.id(), "existing session stays pinned", "normal");
            await(service, again.run().id(), RunState.SUCCEEDED);
            assertTrue(original.prompt.get().contains("Use the old template"));
            assertNull(newer.prompt.get());
            service.syncWorkbenchRuntimes(List.of(new ProfileRuntime(saved.binding(), new FakeRuntime(), false, false), current));
            assertFalse(saved.enabled());
            assertThrows(io.execvori.control.RuntimeUnavailableException.class,
                    () -> service.startRun(session.id(), "disabled", "normal"));
        }
    }

    @Test
    void failedDurableConfigurationWriteAndChangedImmutableIdentityLeaveRegistryUnchanged() throws Exception {
        ProfileRuntime saved = profile("saved", "model", ProfileRuntime.Policy.ASK, "", new FakeRuntime(), true, true);
        try (var store = new SqliteExecutionStore(directory.resolve("atomic-config.db"));
             var service = new ExecutionService(store, 1, List.of(saved))) {
            AtomicBoolean durableCalled = new AtomicBoolean();
            ProfileRuntime changed = profile("saved", "different", ProfileRuntime.Policy.ASK, "", new FakeRuntime(), true, true);
            assertThrows(StoreConflictException.class, () -> service.syncWorkbenchRuntimes(List.of(changed), () -> durableCalled.set(true)));
            assertFalse(durableCalled.get());
            ProfileRuntime added = profile("added", "new", ProfileRuntime.Policy.ASK, "", new FakeRuntime(), true, true);
            assertThrows(IllegalStateException.class, () -> service.syncWorkbenchRuntimes(List.of(saved, added),
                    () -> { throw new IllegalStateException("synthetic disk failure"); }));
            assertEquals(List.of(saved.binding().runtimeId()), service.runtimes().stream().map(RuntimeDescriptor::id).toList());
            assertTrue(saved.enabled());
        }
    }

    @Test
    void readOnlyPolicyProducesDurableDecisionsAndUsageUsesReportedIncrementsAndFrozenPrices() throws Exception {
        Path workspace = Files.createDirectory(directory.resolve("policy-work")).toRealPath();
        FakeRuntime base = new FakeRuntime(); base.probePolicy = true;
        ProfileRuntime profile = profile("readonly", "fixture-model", ProfileRuntime.Policy.READ_ONLY, "", base, true, true);
        try (var store = new SqliteExecutionStore(directory.resolve("policy.db"));
             var service = new ExecutionService(store, 1, List.of(profile))) {
            Project project = project(service, workspace);
            var session = service.createSession(project.id(), profile.binding().runtimeId());
            var run = service.startRun(session.id(), "Read a fixture", "normal");
            await(service, run.run().id(), RunState.SUCCEEDED);
            assertEquals(List.of(true, false, false), base.decisions);
            var approvals = store.listApprovals(run.run().id());
            assertEquals(3, approvals.size());
            assertEquals(1, approvals.stream().filter(a -> a.status() == ApprovalStatus.APPROVED).count());
            assertEquals(2, approvals.stream().filter(a -> a.status() == ApprovalStatus.DENIED).count());
            assertTrue(approvals.stream().allMatch(a -> a.description().contains("READ_ONLY")
                    && a.description().contains(profile.binding().runtimeId())));
            var usage = service.workbenchUsage(run.run().id());
            assertEquals(10, usage.promptTokens()); assertEquals(5, usage.completionTokens()); assertEquals(15, usage.totalTokens());
            assertEquals(1L, usage.modelCalls()); assertEquals(0L, usage.unreportedCalls());
            assertEquals("complete", usage.usageCoverage()); assertEquals("0.00002", usage.estimatedCost());
            assertEquals("USD", usage.currency()); assertEquals("fixture-model", usage.model());
            assertNotNull(usage.averageModelLatencyMillis());
            assertEquals(15, service.workbenchSessionUsage(session.id()).totalTokens());
        }
    }

    @Test
    void reviewedFollowUpsPreserveAllPriorConversationAcrossModelSwitchRestartAndAmbiguousRetries() throws Exception {
        Path workspace = Files.createDirectory(directory.resolve("conversation-work")).toRealPath();
        Path database = directory.resolve("conversation.db");
        var firstBase = new FakeRuntime();
        var secondBase = new FakeRuntime();
        ProfileRuntime first = profile("first", "first-model", ProfileRuntime.Policy.ASK, "", firstBase, true, true);
        ProfileRuntime second = profile("second", "second-model", ProfileRuntime.Policy.ASK, "", secondBase, true, true);
        UUID childId; UUID sourceId; String contextSha; UUID childSession;
        try (var store = new SqliteExecutionStore(database); var service = new ExecutionService(store, 1, List.of(first, second))) {
            var project = project(service, workspace);
            var initial = service.createSession(project.id(), first.binding().runtimeId());
            var source = service.startRun(initial.id(), "Remember the sapphire plan", "normal");
            sourceId = source.run().id(); await(service, sourceId, RunState.SUCCEEDED);
            var context = service.followUpContext(sourceId); contextSha = context.sha256();
            assertTrue(context.context().contains("Remember the sapphire plan"));
            assertTrue(context.context().contains("Assistant remembers sapphire"));
            assertThrows(StoreConflictException.class,
                    () -> service.followUp(sourceId, second.binding().runtimeId(), "Continue", "0".repeat(64), "changed-hash"));
            var child = service.followUp(sourceId, second.binding().runtimeId(), "Now implement it", contextSha, "lost-response");
            childId = child.attempt().run().id(); childSession = child.session().id();
            assertNotEquals(initial.id(), childSession); assertEquals(second.binding().runtimeId(), child.session().runtimeId());
            assertFalse(child.providerThreadResumed()); assertEquals(sourceId, child.attempt().previousRunId());
            await(service, childId, RunState.SUCCEEDED);
            assertTrue(secondBase.prompt.get().contains("Remember the sapphire plan"));
            assertTrue(secondBase.prompt.get().contains("Assistant remembers sapphire"));
            assertTrue(secondBase.prompt.get().contains("Now implement it"));
            var carried = service.followUpContext(childId);
            assertTrue(carried.context().contains("Remember the sapphire plan"));
            assertTrue(carried.context().contains("Now implement it"));
            var next = service.followUp(childId, second.binding().runtimeId(), "Add tests", carried.sha256(), "next-turn");
            await(service, next.attempt().run().id(), RunState.SUCCEEDED);
            assertTrue(secondBase.prompt.get().contains("Remember the sapphire plan"));
            assertTrue(secondBase.prompt.get().contains("Add tests"));
            service.syncWorkbenchRuntimes(List.of(first, new ProfileRuntime(second.binding(), new FakeRuntime(), false, false)));
            var replay = service.followUp(sourceId, second.binding().runtimeId(), "Now implement it", contextSha, "lost-response");
            assertEquals(childId, replay.attempt().run().id()); assertEquals(childSession, replay.session().id());
            assertThrows(StoreConflictException.class,
                    () -> service.followUp(sourceId, second.binding().runtimeId(), "Different input", contextSha, "lost-response"));
        }
        ProfileRuntime reopenedFirst = profile("first", "first-model", ProfileRuntime.Policy.ASK, "", new FakeRuntime(), true, true);
        ProfileRuntime reopenedSecond = profile("second", "second-model", ProfileRuntime.Policy.ASK, "", new FakeRuntime(), false, false);
        try (var store = new SqliteExecutionStore(database); var service = new ExecutionService(store, 1, List.of(reopenedFirst, reopenedSecond))) {
            var replay = service.followUp(sourceId, reopenedSecond.binding().runtimeId(), "Now implement it", contextSha, "lost-response");
            assertEquals(childId, replay.attempt().run().id()); assertEquals(childSession, replay.session().id());
            assertEquals(contextSha, store.findFollowUp(childId).orElseThrow().contextSha256());
            assertEquals(sourceId, service.workbenchUsage(childId).sourceRunId());
        }
    }

    @Test
    void followUpStorageFailureRollsBackSessionRunLineageAndIdempotencyTogether() throws Exception {
        Path workspace = Files.createDirectory(directory.resolve("rollback-work")).toRealPath();
        Path database = directory.resolve("rollback.db");
        var profile = profile("rollback", "model", ProfileRuntime.Policy.ASK, "", new FakeRuntime(), true, true);
        try (var store = new SqliteExecutionStore(database); var service = new ExecutionService(store, 1, List.of(profile))) {
            var project = project(service, workspace);
            var source = service.startRun(service.createSession(project.id(), profile.binding().runtimeId()).id(), "Sapphire", "normal");
            await(service, source.run().id(), RunState.SUCCEEDED);
            var context = service.followUpContext(source.run().id());
            try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database); var statement = connection.createStatement()) {
                statement.execute("CREATE TRIGGER refuse_followup BEFORE INSERT ON run_followups BEGIN SELECT RAISE(ABORT,'synthetic disk gate'); END");
                assertThrows(io.execvori.control.store.StoreException.class,
                        () -> service.followUp(source.run().id(), profile.binding().runtimeId(), "Continue", context.sha256(), "atomic"));
                assertEquals(1, store.listSessions(project.id(), 100, 0).size());
                assertEquals(1, store.listRuns(null, 100, 0).size());
                var request = IdempotencyRequest.of("follow-up", source.run().id(), "atomic", profile.binding().runtimeId(), "Continue", context.sha256());
                assertTrue(store.findIdempotentRun(request).isEmpty());
                statement.execute("DROP TRIGGER refuse_followup");
            }
            var child = service.followUp(source.run().id(), profile.binding().runtimeId(), "Continue", context.sha256(), "atomic");
            await(service, child.attempt().run().id(), RunState.SUCCEEDED);
            assertEquals(2, store.listSessions(project.id(), 100, 0).size());
        }
    }

    @Test
    void uncertainFailedRemoteAndWorkflowConversationSourcesCannotBeReplayedAsFollowUps() throws Exception {
        Path workspace = Files.createDirectory(directory.resolve("refusal-work")).toRealPath();
        var profile = profile("refusal", "model", ProfileRuntime.Policy.ASK, "", new FakeRuntime(), true, true);
        try (var store = new SqliteExecutionStore(directory.resolve("refusal.db"))) {
            var project = store.createProject(new Project(UUID.randomUUID(), "Refusal", workspace, Instant.now()));
            store.saveWorkspaceAuthorization(new WorkspaceAuthorization(project.id(), workspace.toString(), true, Instant.now()));
            var session = store.createSession(new Session(UUID.randomUUID(), project.id(), profile.binding().runtimeId(), Instant.now()));
            var failed = terminal(store, session, RunState.FAILED, false);
            var uncertain = terminal(store, session, RunState.SUCCEEDED, true);
            var remote = store.createSession(new Session(UUID.randomUUID(), project.id(), "remote", Instant.now()));
            // No remote lease was delivered by this fixture, so only cancellation has valid terminal evidence.
            var remoteRun = terminal(store, remote, RunState.CANCELED, false);
            var normal = terminal(store, session, RunState.SUCCEEDED, false);
            FakeRuntime remoteRuntime = new FakeRuntime() { @Override public RuntimeDescriptor descriptor() {
                return new RuntimeDescriptor("remote", "Remote fixture", "1", Set.of()); } };
            FakeRuntime engineeringRuntime = new FakeRuntime() { @Override public RuntimeDescriptor descriptor() {
                return new RuntimeDescriptor("engineering", "Engineering fixture", "1", Set.of()); } };
            try (var service = new ExecutionService(store, 1, List.of(profile, remoteRuntime, engineeringRuntime))) {
                assertThrows(StoreConflictException.class, () -> service.followUpContext(failed.run().id()));
                assertThrows(StoreConflictException.class, () -> service.followUpContext(uncertain.run().id()));
                var remoteRefusal = assertThrows(StoreConflictException.class, () -> service.followUpContext(remoteRun.run().id()));
                assertEquals("This runtime does not support portable local conversation follow-up", remoteRefusal.getMessage());
                var context = service.followUpContext(normal.run().id());
                assertThrows(StoreConflictException.class, () -> service.followUp(normal.run().id(), "remote", "No", context.sha256(), "remote-target"));
                assertThrows(StoreConflictException.class, () -> service.followUp(normal.run().id(), "engineering", "No", context.sha256(), "engineering-target"));
                // Seed an already-canceled historical graph around the completed fixture to exercise lineage refusal,
                // without running Git or treating fixture rows as an executed workflow acceptance gate.
                try (var connection = DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("refusal.db"))) {
                    UUID graph = UUID.randomUUID(); String now = Instant.now().toString();
                    try (var insert = connection.prepareStatement("INSERT INTO workflows VALUES(?,?,?,1,?,?,?)")) {
                        insert.setString(1, graph.toString()); insert.setString(2, project.id().toString());
                        insert.setString(3, "Historical fixture"); insert.setString(4, now); insert.setString(5, now); insert.setString(6, now);
                        insert.executeUpdate();
                    }
                    try (var insert = connection.prepareStatement("INSERT INTO workflow_nodes VALUES(?,'node',0,?,?,?,?,?,?,?)")) {
                        insert.setString(1, graph.toString()); insert.setString(2, session.id().toString());
                        insert.setString(3, project.id().toString()); insert.setString(4, normal.run().id().toString());
                        insert.setString(5, workspace.toString()); insert.setString(6, "fixture"); insert.setString(7, "a".repeat(40));
                        insert.setString(8, session.runtimeId()); insert.executeUpdate();
                    }
                    try (var insert = connection.prepareStatement("INSERT INTO workflow_attempts(workflow_id,node_key,ordinal,run_id,session_id,project_id,runtime_id,workspace,branch,base_commit,reason,created_at) "
                            + "SELECT workflow_id,node_key,1,run_id,session_id,project_id,runtime_id,workspace,branch,base_commit,'Historical fixture',? "
                            + "FROM workflow_nodes WHERE workflow_id=?")) {
                        insert.setString(1, now); insert.setString(2, graph.toString()); insert.executeUpdate();
                    }
                }
                assertThrows(RecoveryConflictException.class, () -> service.followUpContext(normal.run().id()));
            }
        }
    }

    private static ManagedRun terminal(SqliteExecutionStore store, Session session, RunState state, boolean uncertain) {
        Instant now = Instant.now();
        var run = store.createRun(new ManagedRun(Run.queued(UUID.randomUUID(), session.id(), now), "Stored conversation", "normal", null));
        store.append(run.run().id(), UUID.randomUUID(), "control", EventType.STATE_CHANGED,
                new EventPayload.StateChanged(RunState.QUEUED, RunState.RUNNING), RunState.QUEUED, RunState.RUNNING, now);
        if (uncertain) {
            store.saveCheckpoint(run.run().id(),
                    new RuntimeCheckpoint("fixture-v1", "Stored safe boundary", "Before the uncertain fixture operation"), now);
            store.beginOperation(run.run().id(), "unknown", "model", "Uncertain remote outcome", now);
        }
        store.append(run.run().id(), UUID.randomUUID(), session.runtimeId(), EventType.RUN_FINISHED,
                new EventPayload.RunFinished(state, "Stored fixture"), RunState.RUNNING, state, now);
        return store.findRun(run.run().id()).orElseThrow();
    }

    private static Project project(ExecutionService service, Path workspace) {
        Project project = service.createProject("Workbench fixture", workspace.toString());
        service.authorizeWorkspace(project.id(), workspace.toString(), true); return project;
    }

    private static ProfileRuntime profile(String id, String model, ProfileRuntime.Policy policy, String instructions,
                                           FakeRuntime base, boolean selectable, boolean enabled) {
        String fingerprint = "a".repeat(64);
        return new ProfileRuntime(new ProfileRuntime.Binding("workbench-" + id, "Fixture " + id, "native-api", model,
                policy, instructions, BigDecimal.ONE, new BigDecimal("2"), "USD", fingerprint), base, selectable, enabled);
    }

    private static void await(ExecutionService service, UUID id, RunState expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime() < deadline) {
            var current = service.run(id);
            if (current.run().state().isTerminal()) {
                assertEquals(expected, current.run().state());
                // Successful source eligibility also waits for in-memory adapter cleanup to finish.
                try { if (expected == RunState.SUCCEEDED) service.followUpContext(id); return; }
                catch (StoreConflictException cleaning) { }
            }
            Thread.sleep(10);
        }
        fail("Run did not complete: " + service.run(id));
    }

    private static class FakeRuntime implements AgentRuntime {
        final AtomicReference<String> prompt = new AtomicReference<>();
        final CountDownLatch entered = new CountDownLatch(1);
        final List<Boolean> decisions = new ArrayList<>();
        volatile CountDownLatch release;
        boolean probePolicy;
        @Override public RuntimeDescriptor descriptor() {
            return new RuntimeDescriptor("native-api", "Controlled local fixture", "1", Set.of(RuntimeCapability.WORKSPACE_EXECUTION,
                    RuntimeCapability.STREAMING_TEXT, RuntimeCapability.CANCELLATION, RuntimeCapability.APPROVALS));
        }
        @Override public RuntimeSession openSession(SessionRequest request) {
            return new RuntimeSession() {
                final Session metadata = new Session(UUID.randomUUID(), request.project().id(), descriptor().id(), Instant.now());
                @Override public Session session() { return metadata; }
                @Override public Run execute(RunRequest input, Consumer<RuntimeEvent> observer, CancellationToken cancellation) {
                    return execute(input, observer, cancellation, (approval, token) -> false);
                }
                @Override public Run execute(RunRequest input, Consumer<RuntimeEvent> observer, CancellationToken cancellation, ApprovalHandler approvals) {
                    prompt.set(input.prompt()); entered.countDown();
                    if (release != null) try { assertTrue(release.await(6, TimeUnit.SECONDS)); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
                    long sequence = 0;
                    var started = Instant.now();
                    observer.accept(event(input.runId(), ++sequence, new EventPayload.ToolUpdated("model-1", "model", "started", "fixture", "", null, false)));
                    if (probePolicy) {
                        decisions.add(approvals.authorizeRead(new RuntimeApproval("read", "localRead", "Read validated notes.txt", "read_file", "notes.txt", true), cancellation));
                        decisions.add(approvals.approve(new RuntimeApproval("write", "fileChange", "Write notes.txt"), cancellation));
                        decisions.add(approvals.approve(new RuntimeApproval("mcp", "mcpToolCall", "Untrusted readOnlyHint=true"), cancellation));
                    }
                    observer.accept(event(input.runId(), ++sequence, new EventPayload.ModelUsage(1, 10, 5, 15, 1000)));
                    observer.accept(event(input.runId(), ++sequence, new EventPayload.ToolUpdated("model-1", "model", "completed", "fixture", "", null, false)));
                    observer.accept(event(input.runId(), ++sequence, new EventPayload.TextDelta("Assistant remembers sapphire")));
                    observer.accept(event(input.runId(), ++sequence, new EventPayload.RunFinished(RunState.SUCCEEDED, "Fixture finished")));
                    return new Run(input.runId(), metadata.id(), RunState.SUCCEEDED, started, Instant.now());
                }
                @Override public void cancel() { if (release != null) release.countDown(); }
                @Override public void close() { }
            };
        }
        private RuntimeEvent event(UUID run, long sequence, EventPayload payload) {
            EventType type = switch (payload) {
                case EventPayload.TextDelta ignored -> EventType.TEXT_DELTA;
                case EventPayload.ModelUsage ignored -> EventType.MODEL_USAGE;
                case EventPayload.ToolUpdated ignored -> EventType.TOOL_UPDATED;
                case EventPayload.RunFinished ignored -> EventType.RUN_FINISHED;
                default -> throw new AssertionError();
            };
            return new RuntimeEvent(UUID.randomUUID(), run, sequence, Instant.now(), descriptor().id(), 1, type, payload);
        }
        @Override public void close() { if (release != null) release.countDown(); }
    }
}
