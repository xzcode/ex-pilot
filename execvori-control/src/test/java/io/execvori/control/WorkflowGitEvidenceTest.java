package io.execvori.control;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Real temporary Git repositories and file effects; no model, network or credential is used. */
@Timeout(60)
class WorkflowGitEvidenceTest {
    @TempDir Path temporary;

    @Test
    void checksExactCleanBaseIncludingIgnoredFilesHiddenIndexFlagsAndUnsafeFilters() throws Exception {
        Path root = repository();
        String base = head(root);
        assertEquals(root.resolve(".git").toString(), WorkflowGitEvidence.requireCleanBase(root, base));
        Files.writeString(root.resolve("untracked.txt"), "local");
        assertThrows(WorktreeConflictException.class, () -> WorkflowGitEvidence.requireCleanBase(root, base));
        Files.delete(root.resolve("untracked.txt"));
        Files.createDirectory(root.resolve("build-cache"));
        Files.writeString(root.resolve("build-cache/output"), "ignored");
        assertThrows(WorktreeConflictException.class, () -> WorkflowGitEvidence.requireCleanBase(root, base));
        Files.delete(root.resolve("build-cache/output")); Files.delete(root.resolve("build-cache"));
        git(root, "update-index", "--assume-unchanged", "source.txt");
        assertThrows(WorktreeConflictException.class, () -> WorkflowGitEvidence.requireCleanBase(root, base));
        git(root, "update-index", "--no-assume-unchanged", "source.txt");
        git(root, "config", "filter.must-not-run.clean", "must-not-run");
        assertThrows(WorktreeConflictException.class, () -> WorkflowGitEvidence.requireCleanBase(root, base));
        git(root, "config", "--unset", "filter.must-not-run.clean");
        git(root, "config", "extensions.partialClone", "origin");
        assertThrows(WorktreeConflictException.class, () -> WorkflowGitEvidence.requireCleanBase(root, base));
        git(root, "config", "--unset", "extensions.partialClone");
        assertEquals(root.resolve(".git").toString(), WorkflowGitEvidence.requireCleanBase(root, base));
    }

    @Test
    void snapshotsCommittedStagedUnstagedRenamedDeletedBinaryAndUntrackedChanges() throws Exception {
        Path root = repository();
        String base = head(root);
        Files.writeString(root.resolve("source.txt"), "committed\n");
        git(root, "add", "source.txt"); commit(root, "first node commit");
        Files.move(root.resolve("rename-me.txt"), root.resolve("renamed.txt"));
        git(root, "add", "rename-me.txt", "renamed.txt");
        Files.writeString(root.resolve("source.txt"), "unstaged after commit\n");
        Files.delete(root.resolve("delete-me.txt"));
        Files.write(root.resolve("binary.dat"), new byte[] { 0, 1, 2, 3, (byte) 255 });
        Files.createDirectory(root.resolve("build-cache"));
        Files.writeString(root.resolve("build-cache/output"), "ignored output");
        var evidence = WorkflowGitEvidence.snapshot(root, base);
        Map<String, WorkflowGitEvidence.ChangedPath> paths = new LinkedHashMap<>();
        evidence.changes().forEach(path -> paths.put(path.path(), path));
        assertEquals(5, paths.size());
        assertEquals("DELETED", paths.get("rename-me.txt").kind());
        assertEquals("DELETED", paths.get("delete-me.txt").kind());
        assertEquals(5, paths.get("binary.dat").bytes());
        assertEquals(WorkflowGitEvidence.digest("unstaged after commit\n"), paths.get("source.txt").sha256());
        assertEquals(WorkflowGitEvidence.digest("rename\n"), paths.get("renamed.txt").sha256());
        assertEquals(List.of("build-cache/output"), evidence.ignoredPaths());
        assertNotEquals(base, evidence.headCommit());
        assertEquals(evidence, WorkflowGitEvidence.snapshot(root, base));
        assertThrows(WorktreeConflictException.class, () -> WorkflowGitEvidence.requireCleanBase(root, base));
        Files.writeString(root.resolve("source.txt"), "another value\n");
        assertNotEquals(evidence.sha256(), WorkflowGitEvidence.snapshot(root, base).sha256());
    }

    @Test
    void includesStagedChangesWhenWorkingTreeBytesReturnToTheCommonBase() throws Exception {
        Path root = repository();
        String base = head(root);
        Path left = checkout(root, "staged-left");
        Path right = checkout(root, "staged-right");
        Files.writeString(left.resolve("source.txt"), "staged only\n");
        git(left, "add", "source.txt");
        Files.writeString(left.resolve("source.txt"), "base\n");
        assertEquals("", git(left, "diff", "--name-only", base, "--").strip());
        assertEquals("source.txt", git(left, "diff", "--cached", "--name-only", base, "--").strip());
        Files.writeString(right.resolve("source.txt"), "right\n");

        var first = WorkflowGitEvidence.snapshot(left, base);
        assertEquals(List.of("source.txt"), first.changes().stream().map(WorkflowGitEvidence.ChangedPath::path).toList());
        assertEquals(WorkflowGitEvidence.digest("base\n"), first.changes().getFirst().sha256());
        var overlaps = WorkflowGitEvidence.overlaps(Map.of("left", first, "right", WorkflowGitEvidence.snapshot(right, base)));
        assertEquals(1, overlaps.size());
        assertEquals("source.txt", overlaps.getFirst().firstPath());
        assertEquals("source.txt", overlaps.getFirst().secondPath());

        Files.writeString(left.resolve("source.txt"), "different staged bytes\n");
        git(left, "add", "source.txt");
        Files.writeString(left.resolve("source.txt"), "base\n");
        var second = WorkflowGitEvidence.snapshot(left, base);
        assertEquals(first.changes(), second.changes());
        assertNotEquals(first.indexAndStatusSha256(), second.indexAndStatusSha256());
        assertNotEquals(first.sha256(), second.sha256());
    }

    @Test
    void detectsSamePathAndParentPathOverlapsWithoutSelectingAWinner() throws Exception {
        Path root = repository();
        String base = head(root);
        Path left = checkout(root, "left");
        Path right = checkout(root, "right");
        Files.writeString(left.resolve("source.txt"), "left\n");
        Files.writeString(right.resolve("source.txt"), "right\n");
        Files.writeString(left.resolve("feature"), "a file");
        Files.createDirectory(right.resolve("feature"));
        Files.writeString(right.resolve("feature/item.txt"), "a nested file");
        Map<String, WorkflowGitEvidence.Snapshot> evidence = new LinkedHashMap<>();
        evidence.put("left", WorkflowGitEvidence.snapshot(left, base));
        evidence.put("right", WorkflowGitEvidence.snapshot(right, base));
        var conflicts = WorkflowGitEvidence.overlaps(evidence);
        assertEquals(2, conflicts.size());
        assertTrue(conflicts.stream().anyMatch(value -> value.firstPath().equals("source.txt") && value.secondPath().equals("source.txt")));
        assertTrue(conflicts.stream().anyMatch(value -> value.firstPath().equals("feature") && value.secondPath().equals("feature/item.txt")));
        assertEquals("left\n", Files.readString(left.resolve("source.txt")));
        assertEquals("right\n", Files.readString(right.resolve("source.txt")));
        assertEquals("base\n", Files.readString(root.resolve("source.txt")));
    }

    @Test
    void keepsIndependentChangesSeparateAndRejectsMixedRepositoriesAndBases() throws Exception {
        Path root = repository();
        String base = head(root);
        Path left = checkout(root, "independent-left");
        Path right = checkout(root, "independent-right");
        Files.writeString(left.resolve("left.txt"), "left\n");
        Files.writeString(right.resolve("right.txt"), "right\n");
        assertTrue(WorkflowGitEvidence.overlaps(Map.of("left", WorkflowGitEvidence.snapshot(left, base),
                "right", WorkflowGitEvidence.snapshot(right, base))).isEmpty());
        git(right, "add", "right.txt"); commit(right, "different base");
        assertThrows(WorktreeConflictException.class, () -> WorkflowGitEvidence.overlaps(Map.of("left", WorkflowGitEvidence.snapshot(left, base),
                "right", WorkflowGitEvidence.snapshot(right, head(right)))));
    }

    @Test
    void detectsCaseEquivalentPathsWhenRepositoryCasePolicyRequiresIt() throws Exception {
        Path root = repository();
        String base = head(root);
        Path left = checkout(root, "case-left");
        Path right = checkout(root, "case-right");
        git(root, "config", "core.ignorecase", "true");
        Files.writeString(left.resolve("NewFile.txt"), "left");
        Files.writeString(right.resolve("newfile.txt"), "right");
        var a = WorkflowGitEvidence.snapshot(left, base);
        var b = WorkflowGitEvidence.snapshot(right, base);
        assertTrue(a.caseInsensitive());
        assertEquals(1, WorkflowGitEvidence.overlaps(Map.of("left", a, "right", b)).size());
    }

    @Test
    void hashesSymlinkTextWithoutReadingItsTargetAndRefusesDirectoryTraversal() throws Exception {
        Path root = repository();
        String base = head(root);
        Path outside = Files.createDirectory(temporary.resolve("outside"));
        Files.writeString(outside.resolve("file.txt"), "outside secret content");
        try { Files.createSymbolicLink(root.resolve("link"), outside.resolve("file.txt")); }
        catch (Exception unsupported) { Assumptions.abort("Symbolic links are unavailable for this test account"); }
        var link = WorkflowGitEvidence.snapshot(root, base).changes().stream().filter(path -> path.path().equals("link")).findFirst().orElseThrow();
        assertEquals("SYMLINK", link.kind());
        assertEquals(WorkflowGitEvidence.digest(outside.resolve("file.txt").toString()), link.sha256());
        assertNotEquals(WorkflowGitEvidence.digest("outside secret content"), link.sha256());
        Files.delete(root.resolve("dir/file.txt")); Files.delete(root.resolve("dir"));
        Files.createSymbolicLink(root.resolve("dir"), outside);
        assertThrows(WorktreeConflictException.class, () -> WorkflowGitEvidence.snapshot(root, base));
        assertEquals("outside secret content", Files.readString(outside.resolve("file.txt")));
    }

    @Test
    void refusesUnresolvedOperationsSubmodulesAndUnsafeNames() throws Exception {
        Path root = repository();
        String base = head(root);
        Files.writeString(root.resolve(".git/MERGE_HEAD"), base);
        assertThrows(WorktreeConflictException.class, () -> WorkflowGitEvidence.snapshot(root, base));
        Files.delete(root.resolve(".git/MERGE_HEAD"));
        git(root, "update-index", "--add", "--cacheinfo", "160000," + base + ",module");
        assertThrows(WorktreeConflictException.class, () -> WorkflowGitEvidence.snapshot(root, base));
        git(root, "update-index", "--force-remove", "module");
        if (!System.getProperty("os.name").toLowerCase().contains("windows")) {
            Files.writeString(root.resolve("unsafe\nname"), "ambiguous report name");
            assertThrows(WorktreeConflictException.class, () -> WorkflowGitEvidence.snapshot(root, base));
        }
    }

    @Test
    void fileReviewSeparatesCommittedAndIndexTextWithoutRunningFilters() throws Exception {
        Path root = repository();
        String base = head(root);
        Files.writeString(root.resolve("source.txt"), "staged text\n");
        git(root, "add", "--", "source.txt");
        Files.writeString(root.resolve("source.txt"), "working text\n");
        Files.delete(root.resolve("delete-me.txt"));
        Files.writeString(root.resolve("new.txt"), "new text\n");
        Files.writeString(root.resolve("literal[1].txt"), "literal\n");
        git(root, "--literal-pathspecs", "add", "--", "literal[1].txt");
        var changes = WorkflowGitEvidence.reviewChanges(root);
        assertEquals(base, changes.head());
        assertTrue(changes.changes().contains(new WorkflowGitEvidence.ReviewChange("source.txt", "M", "M")));
        assertTrue(changes.changes().contains(new WorkflowGitEvidence.ReviewChange("delete-me.txt", " ", "D")));
        assertTrue(changes.changes().contains(new WorkflowGitEvidence.ReviewChange("new.txt", "?", "?")));
        var file = WorkflowGitEvidence.reviewFile(root, "source.txt", 256 * 1024);
        assertEquals(base, file.head());
        assertEquals("base\n", file.committed().content());
        assertEquals("staged text\n", file.staged().content());
        assertEquals("working text\n", Files.readString(root.resolve("source.txt")));
        var deleted = WorkflowGitEvidence.reviewFile(root, "delete-me.txt", 256 * 1024);
        assertTrue(deleted.committed().present());
        assertTrue(deleted.staged().present());
        var untracked = WorkflowGitEvidence.reviewFile(root, "new.txt", 256 * 1024);
        assertFalse(untracked.committed().present());
        assertFalse(untracked.staged().present());
        var literal = WorkflowGitEvidence.reviewFile(root, "literal[1].txt", 256 * 1024);
        assertEquals("literal\n", literal.staged().content());
        assertThrows(WorktreeConflictException.class, () -> WorkflowGitEvidence.reviewFile(root, "source.txt", 1));
        git(root, "config", "filter.must-not-run.clean", "must-not-run");
        assertThrows(WorktreeConflictException.class, () -> WorkflowGitEvidence.reviewChanges(root));
        assertThrows(WorktreeConflictException.class, () -> WorkflowGitEvidence.reviewFile(root, "source.txt", 256 * 1024));
        git(root, "config", "--unset", "filter.must-not-run.clean");
        assertThrows(WorktreeConflictException.class, () -> WorkflowGitEvidence.reviewChanges(checkout(root, "linked-review")));
    }

    @Test
    void fileReviewSupportsUnbornHeadAndRejectsAlternateObjectStores() throws Exception {
        Path root = Files.createDirectory(temporary.resolve("unborn")).toRealPath();
        git(root, "init", "-b", "main");
        Files.writeString(root.resolve("new.txt"), "first\n");
        git(root, "add", "--", "new.txt");
        var file = WorkflowGitEvidence.reviewFile(root, "new.txt", 256 * 1024);
        assertEquals("", file.head());
        assertFalse(file.committed().present());
        assertEquals("first\n", file.staged().content());
        Files.writeString(root.resolve(".git/objects/info/alternates"), root.resolve("missing").toString());
        assertThrows(WorktreeConflictException.class, () -> WorkflowGitEvidence.reviewChanges(root));
    }

    @Test
    void reviewedIndexStagesOnlySelectedBytesAndUnstagesWithoutCheckout() throws Exception {
        Path root = repository();
        git(root, "config", "core.autocrlf", "false");
        Files.writeString(root.resolve("rename-me.txt"), "other staged\n");
        git(root, "add", "--", "rename-me.txt");
        String other = git(root, "show", ":rename-me.txt");
        Files.writeString(root.resolve("source.txt"), "working review\n");
        var reviewed = WorkflowGitEvidence.reviewFile(root, "source.txt", 256 * 1024);
        var working = new WorkflowGitEvidence.ReviewRevision(true, "100644", "working review\n");
        var staged = WorkflowGitEvidence.editReviewedIndex(root, "source.txt", reviewed, working, "stage", 256 * 1024, () -> { });
        assertEquals(working, staged.staged());
        assertEquals("working review\n", git(root, "show", ":source.txt"));
        assertEquals(other, git(root, "show", ":rename-me.txt"));
        assertThrows(WorktreeConflictException.class, () -> WorkflowGitEvidence.editReviewedIndex(root, "source.txt",
                reviewed, working, "stage", 256 * 1024, () -> { }));
        var unstaged = WorkflowGitEvidence.editReviewedIndex(root, "source.txt", staged, working, "unstage", 256 * 1024, () -> { });
        assertEquals(unstaged.committed(), unstaged.staged());
        assertEquals("working review\n", Files.readString(root.resolve("source.txt")));
        assertEquals(other, git(root, "show", ":rename-me.txt"));
        Files.delete(root.resolve("delete-me.txt"));
        var deleted = WorkflowGitEvidence.reviewFile(root, "delete-me.txt", 256 * 1024);
        var absent = new WorkflowGitEvidence.ReviewRevision(false, "", "");
        var stagedDeletion = WorkflowGitEvidence.editReviewedIndex(root, "delete-me.txt", deleted, absent,
                "stage", 256 * 1024, () -> { });
        assertFalse(stagedDeletion.staged().present());
        var restoredIndex = WorkflowGitEvidence.editReviewedIndex(root, "delete-me.txt", stagedDeletion, absent,
                "unstage", 256 * 1024, () -> { });
        assertTrue(restoredIndex.staged().present());
        assertTrue(Files.notExists(root.resolve("delete-me.txt")));
    }

    @Test
    void reviewedIndexHandlesUnbornHeadAndRejectsIgnoredFilesAndConversionPolicies() throws Exception {
        Path root = Files.createDirectory(temporary.resolve("index-review")).toRealPath();
        git(root, "init", "-b", "main");
        git(root, "config", "core.autocrlf", "false");
        Files.writeString(root.resolve("new.txt"), "first\n");
        var before = WorkflowGitEvidence.reviewFile(root, "new.txt", 256 * 1024);
        var working = new WorkflowGitEvidence.ReviewRevision(true, "100644", "first\n");
        var staged = WorkflowGitEvidence.editReviewedIndex(root, "new.txt", before, working, "stage", 256 * 1024, () -> { });
        assertTrue(staged.staged().present());
        assertEquals("", staged.head());
        var unstaged = WorkflowGitEvidence.editReviewedIndex(root, "new.txt", staged, working, "unstage", 256 * 1024, () -> { });
        assertFalse(unstaged.staged().present());
        assertEquals("first\n", Files.readString(root.resolve("new.txt")));
        Files.writeString(root.resolve(".gitignore"), "new.txt\n");
        assertThrows(WorktreeConflictException.class, () -> WorkflowGitEvidence.editReviewedIndex(root, "new.txt",
                unstaged, working, "stage", 256 * 1024, () -> { }));
        Files.delete(root.resolve(".gitignore"));
        Files.writeString(root.resolve(".gitattributes"), "*.txt ident\n");
        assertThrows(WorktreeConflictException.class, () -> WorkflowGitEvidence.editReviewedIndex(root, "new.txt",
                unstaged, working, "stage", 256 * 1024, () -> { }));
        Files.delete(root.resolve(".gitattributes"));
        git(root, "config", "core.hooksPath", root.resolve("configured-hooks").toString());
        assertThrows(WorktreeConflictException.class, () -> WorkflowGitEvidence.editReviewedIndex(root, "new.txt",
                unstaged, working, "stage", 256 * 1024, () -> { }));
        assertFalse(WorkflowGitEvidence.reviewFile(root, "new.txt", 256 * 1024).staged().present());
    }

    private Path repository() throws Exception {
        Path root = Files.createDirectory(temporary.resolve("repository")).toRealPath();
        git(root, "init", "-b", "main");
        Files.writeString(root.resolve(".gitignore"), "build-cache/\n");
        Files.writeString(root.resolve("source.txt"), "base\n");
        Files.writeString(root.resolve("rename-me.txt"), "rename\n");
        Files.writeString(root.resolve("delete-me.txt"), "delete\n");
        Files.createDirectory(root.resolve("dir")); Files.writeString(root.resolve("dir/file.txt"), "inside\n");
        git(root, "add", "."); commit(root, "seed");
        return root;
    }

    private Path checkout(Path root, String name) throws Exception {
        Path destination = root.getParent().resolve(name);
        git(root, "worktree", "add", "-b", name, destination.toString());
        return destination.toRealPath();
    }

    private static void commit(Path root, String message) throws Exception {
        git(root, "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid", "-c", "commit.gpgsign=false", "commit", "-m", message);
    }

    private static String head(Path root) throws Exception { return git(root, "rev-parse", "HEAD").strip(); }

    private static String git(Path root, String... args) throws Exception {
        List<String> argv = new ArrayList<>(List.of("git", "-C", root.toString())); argv.addAll(List.of(args));
        Process process = new ProcessBuilder(argv).redirectErrorStream(true).start();
        assertTrue(process.waitFor(10, TimeUnit.SECONDS), "Git fixture exceeded its deadline");
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.exitValue(), output);
        return output;
    }
}
