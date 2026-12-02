package io.execvori.storage;

import static org.junit.jupiter.api.Assertions.*;

import io.execvori.control.ExecutionService;
import io.execvori.control.WorkflowEvidenceService;
import io.execvori.control.WorkflowGitEvidence;
import io.execvori.control.WorkspaceAuthorizationException;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.WorkflowEvidence;
import io.execvori.domain.ManagedWorktree;
import io.execvori.domain.Project;
import io.execvori.domain.Workflow;
import io.execvori.domain.WorkflowNodeInput;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Captures real file observations through the same durable service/gates used by HTTP and CLI. */
@Timeout(60)
class WorkflowEvidenceServiceTest {
    @TempDir Path temporary;

    @Test
    void retainsConflictSnapshotsAsImmutableHistoryAndReadsThemAfterRestartWithoutWorkspaceAccess() throws Exception {
        Path root = repository();
        Path database = temporary.resolve("evidence.db");
        UUID workflowId;
        WorkflowEvidence first, second;
        try (var store = new SqliteExecutionStore(database); var executions = new ExecutionService(store, 2)) {
            Fixture fixture = fixture(executions, root, "normal");
            workflowId = fixture.workflow().id();
            awaitEnded(executions, workflowId);
            WorkflowEvidenceService service = new WorkflowEvidenceService(executions, store);
            assertNull(service.evidence(workflowId));
            Files.writeString(Path.of(fixture.left().workspace()).resolve("source.txt"), "left branch output\n");
            Files.writeString(Path.of(fixture.right().workspace()).resolve("source.txt"), "right branch output\n");
            first = service.capture(workflowId);
            assertTrue(first.content().contains("Path overlap review: CONFLICT_REVIEW_REQUIRED"));
            assertTrue(first.content().contains("Overlapping path pairs: 1"));
            assertTrue(first.content().contains("No tool execution evidence was retained for this node."));
            assertTrue(first.content().contains("it does not establish independent test success"));
            assertEquals(WorkflowGitEvidence.digest(first.content()), first.sha256());
            assertEquals(Workflow.State.REVIEW_REQUIRED, executions.workflow(workflowId).state());
            assertEquals("base\n", Files.readString(root.resolve("source.txt")), "Capture never merges into the source checkout");
            Files.writeString(Path.of(fixture.right().workspace()).resolve("source.txt"), "base\n");
            Files.writeString(Path.of(fixture.right().workspace()).resolve("separate.txt"), "independent change\n");
            second = service.capture(workflowId);
            assertTrue(second.content().contains("Path overlap review: NO_OVERLAPPING_PATHS_OBSERVED"));
            assertTrue(second.content().contains("Overlapping path pairs: 0"));
            assertNotEquals(first.sha256(), second.sha256());
            assertEquals(List.of(second, first), store.listWorkflowEvidence(workflowId, 10, 0));
            executions.authorizeWorkspace(fixture.left().projectId(), fixture.left().workspace(), false);
            assertThrows(WorkspaceAuthorizationException.class, () -> service.capture(workflowId));
            assertEquals(second, service.evidence(workflowId), "Historical metadata can be read without reopening the source files");
        }
        // The Git pointer is intentionally unavailable after the snapshot. Historical evidence
        // queries must still work without launching Git or requiring a current workspace grant.
        Files.move(root.resolve(".git"), root.resolve("retained-git-metadata"));
        try (var store = new SqliteExecutionStore(database); var executions = new ExecutionService(store, 2)) {
            WorkflowEvidenceService service = new WorkflowEvidenceService(executions, store);
            assertEquals(second, service.evidence(workflowId));
            assertEquals(first, store.listWorkflowEvidence(workflowId, 10, 0).get(1));
        }
    }

    @Test
    void refusesActiveAndUnrelatedRunsBeforeCapturingAndPreservesPreviousEvidence() throws Exception {
        Path root = repository();
        try (var store = new SqliteExecutionStore(temporary.resolve("active.db")); var executions = new ExecutionService(store, 2)) {
            Fixture fixture = fixture(executions, root, "wait");
            WorkflowEvidenceService service = new WorkflowEvidenceService(executions, store);
            assertThrows(StoreConflictException.class, () -> service.capture(fixture.workflow().id()));
            assertNull(service.evidence(fixture.workflow().id()));
            executions.cancelWorkflow(fixture.workflow().id());
            awaitEnded(executions, fixture.workflow().id());
            WorkflowEvidence historical = service.capture(fixture.workflow().id());
            var other = executions.createSession(fixture.left().projectId(), "stub");
            var run = executions.startRun(other.id(), "unrelated test run", "wait");
            assertThrows(io.execvori.control.WorktreeConflictException.class, () -> service.capture(fixture.workflow().id()));
            assertEquals(historical, service.evidence(fixture.workflow().id()));
            executions.cancel(run.run().id());
        }
    }

    @Test
    void callbackRevalidationPreventsChangedAuthorizationFromProducingEvidence() throws Exception {
        Path root = repository();
        try (var store = new SqliteExecutionStore(temporary.resolve("revalidate.db")); var executions = new ExecutionService(store, 2)) {
            Fixture fixture = fixture(executions, root, "normal");
            awaitEnded(executions, fixture.workflow().id());
            assertThrows(WorkspaceAuthorizationException.class, () -> executions.withWorkflowEvidence(fixture.workflow().id(), workflow -> {
                executions.authorizeWorkspace(fixture.right().projectId(), fixture.right().workspace(), false);
                return "not durable evidence";
            }));
            assertTrue(store.findWorkflowEvidence(fixture.workflow().id()).isEmpty());
        }
    }

    private Fixture fixture(ExecutionService executions, Path root, String scenario) {
        Project parent = executions.createProject("Evidence source", root.toString());
        executions.authorizeWorkspace(parent.id(), root.toString(), true);
        ManagedWorktree left = executions.createManagedWorktree(parent.id(), "Left", root.getParent().resolve("left").toString(), "left", "HEAD", "stub");
        ManagedWorktree right = executions.createManagedWorktree(parent.id(), "Right", root.getParent().resolve("right").toString(), "right", "HEAD", "stub");
        executions.authorizeWorkspace(left.projectId(), left.workspace(), true);
        executions.authorizeWorkspace(right.projectId(), right.workspace(), true);
        Workflow workflow = executions.createWorkflow(parent.id(), "Evidence graph", 2, List.of(
                new WorkflowNodeInput("left", left.sessionId(), "left task", scenario, List.of()),
                new WorkflowNodeInput("right", right.sessionId(), "right task", scenario, List.of())), UUID.randomUUID().toString());
        return new Fixture(workflow, parent, left, right);
    }

    private static void awaitEnded(ExecutionService executions, UUID workflowId) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            try {
                executions.withWorkflowEvidence(workflowId, workflow -> true);
                return;
            } catch (StoreConflictException | io.execvori.control.WorktreeConflictException busy) {
                Thread.sleep(20);
            }
        }
        fail("Workflow did not finish and release its owned workers");
    }

    private Path repository() throws Exception {
        Path root = Files.createDirectory(temporary.resolve("source")).toRealPath();
        git(root, "init", "-b", "main");
        Files.writeString(root.resolve("source.txt"), "base\n");
        git(root, "add", ".");
        git(root, "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid", "-c", "commit.gpgsign=false", "commit", "-m", "seed");
        return root;
    }

    private static String git(Path root, String... args) throws Exception {
        List<String> argv = new ArrayList<>(List.of("git", "-C", root.toString())); argv.addAll(List.of(args));
        Process process = new ProcessBuilder(argv).redirectErrorStream(true).start();
        assertTrue(process.waitFor(10, TimeUnit.SECONDS));
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.exitValue(), output); return output;
    }

    private record Fixture(Workflow workflow, Project parent, ManagedWorktree left, ManagedWorktree right) { }
}
