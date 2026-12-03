package io.execvori.storage;

import static org.junit.jupiter.api.Assertions.*;

import io.execvori.control.ExecutionService;
import io.execvori.control.WorkflowIntegration;
import io.execvori.control.WorkflowIntegrationService;
import io.execvori.control.WorkspaceAuthorizationException;
import io.execvori.control.WorktreeConflictException;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreException;
import io.execvori.control.store.ExecutionStore;
import io.execvori.control.store.WorkflowIntegrationStore;
import io.execvori.domain.ManagedWorktree;
import io.execvori.domain.Project;
import io.execvori.domain.Workflow;
import io.execvori.domain.WorkflowNodeInput;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Durable application, independent target authorization and unknown-outcome recovery with real Git worktrees. */
@Timeout(120)
class WorkflowIntegrationServiceTest {
    @TempDir Path temporary;

    @Test
    void savesReviewedPreviewAppliesOnlyToAnAuthorizedDistinctTargetAndReplaysItsReceipt() throws Exception {
        Path root = repository(); Path database = temporary.resolve("integration.db");
        UUID workflowId, integrationId; WorkflowIntegration receipt;
        try (var store = new SqliteExecutionStore(database); var executions = new ExecutionService(store, 2)) {
            Fixture fixture = fixture(executions, root); workflowId = fixture.workflow().id();
            WorkflowIntegrationService service = new WorkflowIntegrationService(executions, store);
            assertThrows(WorktreeConflictException.class, () -> service.preview(workflowId, fixture.parent().id()));
            assertThrows(WorktreeConflictException.class, () -> service.preview(workflowId, fixture.left().projectId()));
            executions.authorizeWorkspace(fixture.target().projectId(), fixture.target().workspace(), false);
            assertThrows(WorkspaceAuthorizationException.class, () -> service.preview(workflowId, fixture.target().projectId()));
            executions.authorizeWorkspace(fixture.target().projectId(), fixture.target().workspace(), true);
            Files.writeString(Path.of(fixture.left().workspace()).resolve("left.txt"), "left worker\n");
            Files.writeString(Path.of(fixture.right().workspace()).resolve("right.txt"), "right worker\n");
            WorkflowIntegration preview = service.preview(workflowId, fixture.target().projectId()); integrationId = preview.id();
            assertEquals(preview, service.integration(workflowId, integrationId));
            assertThrows(StoreConflictException.class, () -> service.apply(workflowId, integrationId, "0".repeat(64)));
            assertEquals(WorkflowIntegration.State.PREVIEWED, service.integration(workflowId, integrationId).state());
            receipt = service.apply(workflowId, integrationId, preview.sha256());
            assertEquals(WorkflowIntegration.State.APPLIED, receipt.state()); assertNull(receipt.problem());
            assertEquals(preview.resultHead(), git(Path.of(fixture.target().workspace()), "rev-parse", "HEAD").strip());
            assertEquals("left worker\n", Files.readString(Path.of(fixture.target().workspace()).resolve("left.txt")));
            assertEquals("right worker\n", Files.readString(Path.of(fixture.target().workspace()).resolve("right.txt")));
            assertEquals(preview.targetHead(), git(root, "rev-parse", "HEAD").strip());
            assertTrue(store.workflowIntegrationReservations().isEmpty());
            executions.authorizeWorkspace(fixture.target().projectId(), fixture.target().workspace(), false);
            assertEquals(receipt, service.apply(workflowId, integrationId, preview.sha256()), "Lost-response replay reads the retained receipt without reopening Git");
        }
        try (var store = new SqliteExecutionStore(database); var executions = new ExecutionService(store, 2)) {
            WorkflowIntegrationService service = new WorkflowIntegrationService(executions, store);
            assertEquals(receipt, service.integration(workflowId, integrationId));
            assertEquals(List.of(receipt), service.integrations(workflowId, 100, 0));
        }
    }

    @Test
    void staleOutputAndRealConflictsNeverCreateAnApplicationIntent() throws Exception {
        Path root = repository();
        try (var store = new SqliteExecutionStore(temporary.resolve("stale.db")); var executions = new ExecutionService(store, 2)) {
            Fixture fixture = fixture(executions, root); WorkflowIntegrationService service = new WorkflowIntegrationService(executions, store);
            Path left = Path.of(fixture.left().workspace()), right = Path.of(fixture.right().workspace());
            Files.writeString(left.resolve("source.txt"), "reviewed\n");
            var preview = service.preview(fixture.workflow().id(), fixture.target().projectId());
            Files.writeString(left.resolve("source.txt"), "changed\n");
            assertThrows(WorktreeConflictException.class, () -> service.apply(fixture.workflow().id(), preview.id(), preview.sha256()));
            assertEquals(WorkflowIntegration.State.PREVIEWED, service.integration(fixture.workflow().id(), preview.id()).state());
            assertTrue(store.workflowIntegrationReservations().isEmpty());
            Files.writeString(right.resolve("source.txt"), "conflicting\n");
            var conflict = service.preview(fixture.workflow().id(), fixture.target().projectId());
            assertEquals(WorkflowIntegration.State.CONFLICTED, conflict.state()); assertEquals(List.of("source.txt"), conflict.conflicts());
            assertThrows(StoreConflictException.class, () -> service.apply(fixture.workflow().id(), conflict.id(), conflict.sha256()));
            assertTrue(store.workflowIntegrationReservations().isEmpty());
            assertEquals("base\n", Files.readString(Path.of(fixture.target().workspace()).resolve("source.txt")));
        }
    }

    @Test
    void restartRetainsUnknownIntentAndCanonicalAliasReservationUntilExplicitObservationAndRetirement() throws Exception {
        Path root = repository(); Path database = temporary.resolve("recovery.db");
        UUID workflowId, targetProjectId, leftProjectId; WorkflowIntegration preview;
        try (var store = new SqliteExecutionStore(database); var executions = new ExecutionService(store, 2)) {
            Fixture fixture = fixture(executions, root); workflowId = fixture.workflow().id(); targetProjectId = fixture.target().projectId(); leftProjectId = fixture.left().projectId();
            Files.writeString(Path.of(fixture.left().workspace()).resolve("left.txt"), "worker output\n");
            var service = new WorkflowIntegrationService(executions, store); preview = service.preview(workflowId, targetProjectId);
            store.transitionWorkflowIntegration(preview.id(), WorkflowIntegration.State.PREVIEWED, WorkflowIntegration.State.APPLYING, null, Instant.now());
            assertEquals(List.of(fixture.target().workspace()), store.workflowIntegrationReservations());
            assertThrows(StoreConflictException.class, () -> service.apply(workflowId, preview.id(), preview.sha256()));
            // Deliberately simulate an effect whose final receipt was lost. This is not an OS crash claim.
            git(Path.of(fixture.target().workspace()), "read-tree", "-m", "-u", preview.targetHead(), preview.resultHead());
            git(Path.of(fixture.target().workspace()), "update-ref", preview.targetBranch(), preview.resultHead(), preview.targetHead());
        }
        try (var store = new SqliteExecutionStore(database); var executions = new ExecutionService(store, 2)) {
            var service = new WorkflowIntegrationService(executions, store);
            var unknown = service.integration(workflowId, preview.id());
            assertEquals(WorkflowIntegration.State.RECOVERY_REQUIRED, unknown.state()); assertEquals(preview.sha256(), unknown.sha256());
            assertThrows(StoreConflictException.class, () -> service.apply(workflowId, preview.id(), preview.sha256()));
            Project alias = executions.createProject("target alias", preview.targetWorkspace());
            executions.authorizeWorkspace(targetProjectId, preview.targetWorkspace(), false);
            executions.authorizeWorkspace(alias.id(), alias.workspace().toString(), true);
            var session = executions.createSession(alias.id(), "stub");
            assertThrows(RuntimeException.class, () -> executions.startRun(session.id(), "must not enter reserved target", "normal"));
            executions.authorizeWorkspace(alias.id(), alias.workspace().toString(), false);
            executions.authorizeWorkspace(targetProjectId, preview.targetWorkspace(), true);
            assertThrows(IllegalArgumentException.class, () -> service.reconcile(workflowId, preview.id(), false, true, "reviewed"));
            assertThrows(IllegalArgumentException.class, () -> service.reconcile(workflowId, preview.id(), true, false, "reviewed"));
            executions.authorizeWorkspace(leftProjectId, root.getParent().resolve("left").toString(), false);
            var retired = service.reconcile(workflowId, preview.id(), true, true, "Inspected target and confirmed no owned Git process remains");
            assertEquals(WorkflowIntegration.State.RETIRED, retired.state());
            assertTrue(retired.problem().contains(preview.resultHead())); assertTrue(retired.problem().contains("No operation was replayed"));
            assertEquals(preview.resultHead(), git(Path.of(preview.targetWorkspace()), "rev-parse", "HEAD").strip());
            assertEquals("worker output\n", Files.readString(Path.of(preview.targetWorkspace()).resolve("left.txt")));
            assertTrue(store.workflowIntegrationReservations().isEmpty());
            assertEquals(retired, service.reconcile(workflowId, preview.id(), true, true, "lost-response retry"));
            var available = executions.createSession(targetProjectId, "stub");
            assertNotNull(executions.startRun(available.id(), "available after explicit retirement", "normal"));
        }
    }

    @Test
    void lostIntentCommitAcknowledgementRetainsRecoveryWithoutStartingTargetEffects() throws Exception {
        Path root = repository();
        try (var store = new SqliteExecutionStore(temporary.resolve("lost-intent.db")); var executions = new ExecutionService(store, 2)) {
            Fixture fixture = fixture(executions, root);
            Files.writeString(Path.of(fixture.left().workspace()).resolve("left.txt"), "worker output\n");
            boolean[] fault = { false };
            ExecutionStore intercepted = (ExecutionStore) Proxy.newProxyInstance(ExecutionStore.class.getClassLoader(),
                    new Class<?>[] { ExecutionStore.class, WorkflowIntegrationStore.class }, (proxy, method, arguments) -> {
                        final Object result;
                        try { result = method.invoke(store, arguments); }
                        catch (InvocationTargetException error) { throw error.getCause(); }
                        if (!fault[0] && method.getName().equals("transitionWorkflowIntegration")
                                && arguments[1] == WorkflowIntegration.State.PREVIEWED) {
                            fault[0] = true;
                            throw new StoreException("Injected loss of committed APPLYING acknowledgement");
                        }
                        return result;
                    });
            var service = new WorkflowIntegrationService(executions, intercepted);
            var preview = service.preview(fixture.workflow().id(), fixture.target().projectId());
            var unresolved = service.apply(fixture.workflow().id(), preview.id(), preview.sha256());
            assertTrue(fault[0]); assertEquals(WorkflowIntegration.State.RECOVERY_REQUIRED, unresolved.state());
            assertEquals(preview.targetHead(), git(Path.of(fixture.target().workspace()), "rev-parse", "HEAD").strip());
            assertFalse(Files.exists(Path.of(fixture.target().workspace()).resolve("left.txt")));
            assertEquals(List.of(fixture.target().workspace()), store.workflowIntegrationReservations());
            assertThrows(StoreConflictException.class, () -> service.apply(fixture.workflow().id(), preview.id(), preview.sha256()));
            var retired = service.reconcile(fixture.workflow().id(), preview.id(), true, true, "Verified no target effect started");
            assertEquals(WorkflowIntegration.State.RETIRED, retired.state()); assertTrue(store.workflowIntegrationReservations().isEmpty());
        }
    }

    private Fixture fixture(ExecutionService executions, Path root) throws Exception {
        Project parent = executions.createProject("Integration source", root.toString()); executions.authorizeWorkspace(parent.id(), root.toString(), true);
        ManagedWorktree left = executions.createManagedWorktree(parent.id(), "Left", root.getParent().resolve("left").toString(), "left", "HEAD", "stub");
        ManagedWorktree right = executions.createManagedWorktree(parent.id(), "Right", root.getParent().resolve("right").toString(), "right", "HEAD", "stub");
        ManagedWorktree target = executions.createManagedWorktree(parent.id(), "Integration", root.getParent().resolve("integration").toString(), "integration", "HEAD", "stub");
        for (var worktree : List.of(left, right, target)) executions.authorizeWorkspace(worktree.projectId(), worktree.workspace(), true);
        Workflow workflow = executions.createWorkflow(parent.id(), "Integration graph", 2, List.of(
                new WorkflowNodeInput("left", left.sessionId(), "left task", "normal", List.of()),
                new WorkflowNodeInput("right", right.sessionId(), "right task", "normal", List.of())), UUID.randomUUID().toString());
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) {
            try { executions.withWorkflowEvidence(workflow.id(), value -> true); return new Fixture(workflow, parent, left, right, target); }
            catch (StoreConflictException | WorktreeConflictException busy) { Thread.sleep(20); }
        }
        throw new AssertionError("Workflow did not finish and release its workers");
    }
    private Path repository() throws Exception {
        Path root = Files.createDirectory(temporary.resolve("source")).toRealPath(); git(root, "init", "-b", "main"); Files.writeString(root.resolve("source.txt"), "base\n");
        git(root, "add", "."); git(root, "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid", "-c", "commit.gpgsign=false", "commit", "-m", "base"); return root;
    }
    private static String git(Path root, String... arguments) throws Exception {
        List<String> argv = new ArrayList<>(List.of("git", "-C", root.toString())); argv.addAll(List.of(arguments));
        Process process = new ProcessBuilder(argv).redirectErrorStream(true).start(); assertTrue(process.waitFor(10, TimeUnit.SECONDS));
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8); assertEquals(0, process.exitValue(), output); return output;
    }
    private record Fixture(Workflow workflow, Project parent, ManagedWorktree left, ManagedWorktree right, ManagedWorktree target) { }
}
