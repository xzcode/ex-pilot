package io.execvori.control;

import static org.junit.jupiter.api.Assertions.*;

import io.execvori.domain.ManagedWorktree;
import io.execvori.domain.RunState;
import io.execvori.domain.Workflow;
import io.execvori.domain.WorkflowNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Actual local Git snapshots, merge-tree conflicts and compare-and-swap target updates. No provider or network. */
@Timeout(90)
class WorkflowIntegrationGitTest {
    @TempDir Path temporary;

    @Test
    void previewsAndIntegratesActualWorkerBytesWithoutTouchingTheirHeadsIndexesOrFiles() throws Exception {
        Fixture fixture = fixture();
        Files.writeString(fixture.left().resolve("left.txt"), "committed output\n");
        git(fixture.left(), "add", "left.txt"); commit(fixture.left(), "worker commit");
        Files.writeString(fixture.left().resolve("source.txt"), "staged worker bytes\n");
        git(fixture.left(), "add", "source.txt");
        Files.writeString(fixture.left().resolve("source.txt"), "actual current worker bytes\n");
        Files.move(fixture.left().resolve("rename-me.txt"), fixture.left().resolve("renamed.txt"));
        Files.delete(fixture.left().resolve("delete-me.txt"));
        byte[] binary = { 0, 1, (byte) 255, 42 }; Files.write(fixture.right().resolve("binary.dat"), binary);
        Files.writeString(fixture.right().resolve("right.txt"), "right output\n");
        Files.createDirectory(fixture.left().resolve("cache")); Files.writeString(fixture.left().resolve("cache/ignored"), "generated");
        String leftHead = head(fixture.left()), rightHead = head(fixture.right());
        String leftIndex = git(fixture.left(), "ls-files", "--stage", "-z"), rightIndex = git(fixture.right(), "ls-files", "--stage", "-z");
        String leftStatus = git(fixture.left(), "status", "--porcelain=v1", "-z", "--untracked-files=all");
        WorkflowIntegration plan = WorkflowIntegrationGit.preview(fixture.workflow(), fixture.target());
        assertEquals(WorkflowIntegration.State.PREVIEWED, plan.state()); assertTrue(plan.conflicts().isEmpty());
        assertNotEquals(plan.targetHead(), plan.resultHead()); assertEquals(fixture.base(), head(fixture.targetPath()));
        assertEquals(List.of("left", "right"), plan.sources().stream().map(WorkflowIntegration.Source::key).toList());
        assertEquals("actual current worker bytes\n", git(fixture.root(), "show", plan.resultHead() + ":source.txt"));
        assertEquals("base\n", Files.readString(fixture.root().resolve("source.txt")));
        WorkflowIntegrationGit.verifyInputs(fixture.workflow(), plan);
        WorkflowIntegrationGit.apply(plan);
        assertEquals(plan.resultHead(), head(fixture.targetPath()));
        assertEquals("actual current worker bytes\n", Files.readString(fixture.targetPath().resolve("source.txt")));
        assertEquals("committed output\n", Files.readString(fixture.targetPath().resolve("left.txt")));
        assertEquals("right output\n", Files.readString(fixture.targetPath().resolve("right.txt")));
        assertArrayEquals(binary, Files.readAllBytes(fixture.targetPath().resolve("binary.dat")));
        assertFalse(Files.exists(fixture.targetPath().resolve("delete-me.txt"))); assertFalse(Files.exists(fixture.targetPath().resolve("rename-me.txt")));
        assertEquals("rename\n", Files.readString(fixture.targetPath().resolve("renamed.txt")));
        assertFalse(Files.exists(fixture.targetPath().resolve("cache"))); assertEquals("", git(fixture.targetPath(), "status", "--porcelain"));
        assertEquals(leftHead, head(fixture.left())); assertEquals(rightHead, head(fixture.right()));
        assertEquals(leftIndex, git(fixture.left(), "ls-files", "--stage", "-z")); assertEquals(rightIndex, git(fixture.right(), "ls-files", "--stage", "-z"));
        assertEquals(leftStatus, git(fixture.left(), "status", "--porcelain=v1", "-z", "--untracked-files=all"));
        assertEquals(fixture.base(), head(fixture.root()), "The parent branch is never integrated implicitly");
        assertEquals("", git(fixture.root(), "remote"), "Integration has no remote prerequisite or push");
    }

    @Test
    void retainsActualMergeConflictPathsWithoutMaterializingConflictMarkersInAnyCheckout() throws Exception {
        Fixture fixture = fixture();
        Files.writeString(fixture.left().resolve("source.txt"), "left change\n");
        Files.writeString(fixture.right().resolve("source.txt"), "right change\n");
        WorkflowIntegration plan = WorkflowIntegrationGit.preview(fixture.workflow(), fixture.target());
        assertEquals(WorkflowIntegration.State.CONFLICTED, plan.state()); assertNull(plan.resultHead());
        assertEquals(List.of("source.txt"), plan.conflicts());
        assertThrows(WorktreeConflictException.class, () -> WorkflowIntegrationGit.verifyInputs(fixture.workflow(), plan));
        assertEquals(fixture.base(), head(fixture.targetPath()));
        assertEquals("base\n", Files.readString(fixture.targetPath().resolve("source.txt")));
        assertEquals("", git(fixture.targetPath(), "status", "--porcelain"));
        assertEquals("left change\n", Files.readString(fixture.left().resolve("source.txt")));
        assertEquals("right change\n", Files.readString(fixture.right().resolve("source.txt")));
    }

    @Test
    void refusesChangedWorkerFilesIndexAttemptsTargetHeadAndUntrackedTargetFiles() throws Exception {
        Fixture fixture = fixture();
        Files.writeString(fixture.left().resolve("source.txt"), "reviewed\n");
        WorkflowIntegration plan = WorkflowIntegrationGit.preview(fixture.workflow(), fixture.target());
        Files.writeString(fixture.left().resolve("source.txt"), "changed after review\n");
        assertThrows(WorktreeConflictException.class, () -> WorkflowIntegrationGit.verifyInputs(fixture.workflow(), plan));
        Files.writeString(fixture.left().resolve("source.txt"), "reviewed\n");
        git(fixture.left(), "add", "source.txt");
        assertThrows(WorktreeConflictException.class, () -> WorkflowIntegrationGit.verifyInputs(fixture.workflow(), plan));
        git(fixture.left(), "reset", "--", "source.txt");
        WorkflowNode old = fixture.workflow().nodes().getFirst();
        WorkflowNode replacement = new WorkflowNode(old.key(), old.sessionId(), old.projectId(), UUID.randomUUID(), old.dependsOn(),
                old.workspace(), old.branch(), old.baseCommit(), old.runState(), old.runtimeId());
        Workflow changed = new Workflow(fixture.workflow().id(), fixture.workflow().projectId(), "changed", 2, Workflow.State.REVIEW_REQUIRED,
                List.of(replacement, fixture.workflow().nodes().get(1)), Instant.now(), Instant.now(), null);
        assertThrows(WorktreeConflictException.class, () -> WorkflowIntegrationGit.verifyInputs(changed, plan));
        Files.writeString(fixture.targetPath().resolve("untracked.txt"), "operator work\n");
        assertThrows(WorktreeConflictException.class, () -> WorkflowIntegrationGit.apply(plan));
        assertEquals("operator work\n", Files.readString(fixture.targetPath().resolve("untracked.txt")));
        Files.delete(fixture.targetPath().resolve("untracked.txt"));
        Files.writeString(fixture.targetPath().resolve("target.txt"), "target change\n");
        git(fixture.targetPath(), "add", "target.txt"); commit(fixture.targetPath(), "operator target commit");
        String changedHead = head(fixture.targetPath());
        assertThrows(WorktreeConflictException.class, () -> WorkflowIntegrationGit.apply(plan));
        assertEquals(changedHead, head(fixture.targetPath()));
        assertEquals("target change\n", Files.readString(fixture.targetPath().resolve("target.txt")));
    }

    @Test
    void refusesHooksFiltersMergeDriversAndIgnoredTargetFilesBeforeMutation() throws Exception {
        Fixture fixture = fixture(); Files.writeString(fixture.left().resolve("feature.txt"), "worker output\n");
        Path hook = fixture.root().resolve(".git/hooks/post-merge");
        Files.writeString(hook, "#!/bin/sh\nprintf invoked > '" + temporary.resolve("hook-ran") + "'\n");
        hook.toFile().setExecutable(true);
        assertThrows(WorktreeConflictException.class, () -> WorkflowIntegrationGit.preview(fixture.workflow(), fixture.target()));
        assertFalse(Files.exists(temporary.resolve("hook-ran"))); Files.delete(hook);
        git(fixture.root(), "config", "filter.reject.clean", "must-not-execute");
        assertThrows(WorktreeConflictException.class, () -> WorkflowIntegrationGit.preview(fixture.workflow(), fixture.target()));
        git(fixture.root(), "config", "--unset", "filter.reject.clean");
        git(fixture.root(), "config", "merge.reject.driver", "must-not-execute");
        assertThrows(WorktreeConflictException.class, () -> WorkflowIntegrationGit.preview(fixture.workflow(), fixture.target()));
        git(fixture.root(), "config", "--unset", "merge.reject.driver");
        Files.createDirectory(fixture.targetPath().resolve("cache")); Files.writeString(fixture.targetPath().resolve("cache/important"), "operator data");
        assertThrows(WorktreeConflictException.class, () -> WorkflowIntegrationGit.preview(fixture.workflow(), fixture.target()));
        assertEquals(fixture.base(), head(fixture.targetPath())); assertEquals("operator data", Files.readString(fixture.targetPath().resolve("cache/important")));
    }

    @Test
    void stagedOnlyAdditionsMissingFromWorkingFilesDoNotReappearAndConfigurationChangesInvalidatePreview() throws Exception {
        Fixture fixture = fixture();
        Files.writeString(fixture.left().resolve("staged-gone.txt"), "staged bytes\n"); git(fixture.left(), "add", "staged-gone.txt"); Files.delete(fixture.left().resolve("staged-gone.txt"));
        Files.writeString(fixture.right().resolve("result.txt"), "current bytes\n");
        WorkflowIntegration plan = WorkflowIntegrationGit.preview(fixture.workflow(), fixture.target());
        assertFalse(git(fixture.root(), "ls-tree", "-r", "--name-only", plan.resultHead()).contains("staged-gone.txt"));
        assertTrue(git(fixture.left(), "ls-files", "--cached").contains("staged-gone.txt"));
        git(fixture.root(), "config", "core.autocrlf", "false");
        assertThrows(WorktreeConflictException.class, () -> WorkflowIntegrationGit.verifyInputs(fixture.workflow(), plan));
        assertEquals(fixture.base(), head(fixture.targetPath()));
    }

    @Test
    void preservesBothWorkerHistoriesWhenTheirResultingTreesAreIdentical() throws Exception {
        Fixture fixture = fixture();
        Files.writeString(fixture.left().resolve("same.txt"), "same result\n"); git(fixture.left(), "add", "same.txt"); commit(fixture.left(), "left history");
        Files.writeString(fixture.right().resolve("same.txt"), "same result\n"); git(fixture.right(), "add", "same.txt"); commit(fixture.right(), "right history");
        WorkflowIntegration plan = WorkflowIntegrationGit.preview(fixture.workflow(), fixture.target());
        assertEquals(WorkflowIntegration.State.PREVIEWED, plan.state());
        assertEquals("", git(fixture.root(), "merge-base", "--is-ancestor", head(fixture.left()), plan.resultHead()));
        assertEquals("", git(fixture.root(), "merge-base", "--is-ancestor", head(fixture.right()), plan.resultHead()));
        WorkflowIntegrationGit.apply(plan);
        assertEquals("same result\n", Files.readString(fixture.targetPath().resolve("same.txt")));
    }

    private Fixture fixture() throws Exception {
        Path root = Files.createDirectory(temporary.resolve("source")).toRealPath(); git(root, "init", "-b", "main");
        Files.writeString(root.resolve("source.txt"), "base\n"); Files.writeString(root.resolve("rename-me.txt"), "rename\n");
        Files.writeString(root.resolve("delete-me.txt"), "delete\n"); Files.writeString(root.resolve(".gitignore"), "cache/\n");
        git(root, "add", "."); commit(root, "base"); String base = head(root);
        Path left = root.getParent().resolve("left"), right = root.getParent().resolve("right"), targetPath = root.getParent().resolve("integration");
        git(root, "worktree", "add", "-b", "left", left.toString(), base);
        git(root, "worktree", "add", "-b", "right", right.toString(), base);
        git(root, "worktree", "add", "-b", "integration", targetPath.toString(), base);
        UUID parent = UUID.randomUUID(); Instant now = Instant.now();
        WorkflowNode a = new WorkflowNode("left", UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), List.of(), left.toString(), "left", base, RunState.SUCCEEDED, "stub");
        WorkflowNode b = new WorkflowNode("right", UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), List.of("left"), right.toString(), "right", base, RunState.SUCCEEDED, "stub");
        Workflow workflow = new Workflow(UUID.randomUUID(), parent, "integration fixture", 2, Workflow.State.REVIEW_REQUIRED, List.of(b, a), now, now, null);
        ManagedWorktree target = new ManagedWorktree(UUID.randomUUID(), parent, UUID.randomUUID(), UUID.randomUUID(), targetPath.toString(), "integration", base,
                root.resolve(".git").toString(), ManagedWorktree.State.READY, null, now, now);
        return new Fixture(root, left, right, targetPath, base, workflow, target);
    }
    private static void commit(Path root, String message) throws Exception { git(root, "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid", "-c", "commit.gpgsign=false", "commit", "-m", message); }
    private static String head(Path root) throws Exception { return git(root, "rev-parse", "HEAD").strip(); }
    private static String git(Path root, String... arguments) throws Exception {
        List<String> argv = new ArrayList<>(List.of("git", "-C", root.toString())); argv.addAll(List.of(arguments));
        Process process = new ProcessBuilder(argv).redirectErrorStream(true).start();
        assertTrue(process.waitFor(10, TimeUnit.SECONDS)); String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.exitValue(), output); return output;
    }
    private record Fixture(Path root, Path left, Path right, Path targetPath, String base, Workflow workflow, ManagedWorktree target) { }
}
