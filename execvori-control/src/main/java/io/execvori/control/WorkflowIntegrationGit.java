package io.execvori.control;

import io.execvori.domain.ManagedWorktree;
import io.execvori.domain.Workflow;
import io.execvori.domain.WorkflowNode;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Bounded local Git plumbing. Preview writes only objects/private indexes and has no durable target
 * application intent; uncertain cleanup fails and retains temporary data for inspection. Only apply
 * changes a real index, checkout or branch, after its caller commits a durable workspace reservation.
 */
final class WorkflowIntegrationGit {
    private static final int OUTPUT_LIMIT = 4 * 1024 * 1024;
    private WorkflowIntegrationGit() { }

    static WorkflowIntegration preview(Workflow workflow, ManagedWorktree target) {
        Runner git = new Runner();
        Instant now = Instant.now(); UUID id = UUID.randomUUID();
        Path targetPath = Path.of(target.workspace());
        String base = workflow.nodes().getFirst().baseCommit();
        var targetSnapshot = WorkflowGitEvidence.snapshot(targetPath, base);
        requireTarget(target, targetSnapshot);
        git.requirePolicy(targetPath);
        String targetConfig = git.configuration(targetPath);
        git.requireClean(targetPath);
        git.ancestor(targetPath, base, targetSnapshot.headCommit());
        List<WorkflowIntegration.Source> sources = new ArrayList<>();
        Map<String, WorkflowGitEvidence.Snapshot> snapshots = new LinkedHashMap<>();
        for (WorkflowNode node : ordered(workflow)) {
            Path path = Path.of(node.workspace());
            var snapshot = WorkflowGitEvidence.snapshot(path, base);
            if (!snapshot.commonDirectory().equals(targetSnapshot.commonDirectory())
                    || !snapshot.branch().equals("refs/heads/" + node.branch())) {
                throw conflict("Integration sources must retain their reviewed branch and common repository");
            }
            git.requirePolicy(path);
            String configuration = git.configuration(path);
            git.ancestor(path, base, snapshot.headCommit());
            String commit = git.snapshot(path, snapshot, now, id, node.key());
            requireUnchanged(snapshot, WorkflowGitEvidence.snapshot(path, base));
            if (!configuration.equals(git.configuration(path))) throw conflict("Git configuration changed during integration preview");
            snapshots.put(node.key(), snapshot);
            sources.add(new WorkflowIntegration.Source(node.key(), node.runId(), node.workspace(), snapshot.branch(),
                    snapshot.headCommit(), snapshot.sha256(), configuration, commit,
                    snapshot.changes().stream().map(WorkflowGitEvidence.ChangedPath::path).toList()));
        }
        // On case-insensitive workspaces, aliases can overwrite each other even when Git's case-sensitive tree merge is clean.
        if (targetSnapshot.caseInsensitive() || snapshots.values().stream().anyMatch(WorkflowGitEvidence.Snapshot::caseInsensitive)) {
            for (var overlap : WorkflowGitEvidence.overlaps(snapshots)) {
                if (!overlap.firstPath().equals(overlap.secondPath())) {
                    throw conflict("Integration refuses case-equivalent source paths on this filesystem");
                }
            }
        }
        String result = targetSnapshot.headCommit();
        List<String> conflicts = List.of();
        for (var source : sources) {
            Result merged = git.run(targetPath, null, now, true, "merge-tree", "--write-tree", "--name-only", "--no-messages", "-z", result, source.snapshotCommit());
            if (merged.exit() != 0 && merged.exit() != 1) throw conflict("Git could not preview the local integration; inspect its repository state");
            List<String> output = zero(merged.output());
            if (output.isEmpty() || !isCommit(output.getFirst())) throw conflict("Git returned an incomplete integration tree");
            if (merged.exit() == 1) {
                conflicts = output.subList(1, output.size()).stream().filter(value -> !value.isEmpty()).distinct().sorted().toList();
                if (conflicts.isEmpty()) conflicts = List.of("Git reported a conflict without a path inventory");
                result = null;
                break;
            }
            String tree = output.getFirst();
            String previousTree = git.text(targetPath, "rev-parse", result + "^{tree}").strip();
            if (!tree.equals(previousTree) || !git.isAncestor(targetPath, source.snapshotCommit(), result)) {
                result = git.commit(targetPath, tree, List.of(result, source.snapshotCommit()), now,
                        "EX Pilot reviewed integration " + id + " / " + source.key());
            }
        }
        List<String> changed = result == null
                ? sources.stream().flatMap(source -> source.changedPaths().stream()).distinct().sorted().toList()
                : zero(git.text(targetPath, "diff", "--name-only", "--no-renames", "--no-ext-diff", "--no-textconv", "-z", targetSnapshot.headCommit(), result, "--"));
        for (var source : sources) {
            requireUnchanged(snapshots.get(source.key()), WorkflowGitEvidence.snapshot(Path.of(source.workspace()), base));
            if (!source.configurationSha256().equals(git.configuration(Path.of(source.workspace())))) throw conflict("Source Git configuration changed during preview");
        }
        requireUnchanged(targetSnapshot, WorkflowGitEvidence.snapshot(targetPath, base));
        if (!targetConfig.equals(git.configuration(targetPath))) throw conflict("Target Git configuration changed during preview");
        return new WorkflowIntegration(id, workflow.id(), target.projectId(), target.workspace(), targetSnapshot.branch(),
                base, targetSnapshot.headCommit(), targetSnapshot.sha256(), targetConfig, result, null,
                conflicts.isEmpty() ? WorkflowIntegration.State.PREVIEWED : WorkflowIntegration.State.CONFLICTED,
                sources, changed, conflicts, now, now,
                conflicts.isEmpty() ? null : "Git found conflicts; no checkout, real index or branch was changed. Review the listed paths and create a fresh preview.");
    }

    static void verifyInputs(Workflow workflow, WorkflowIntegration plan) {
        Runner git = new Runner();
        List<WorkflowNode> nodes = ordered(workflow);
        if (!workflow.id().equals(plan.workflowId()) || nodes.size() != plan.sources().size()) throw conflict("Workflow attempts changed after integration review");
        for (int index = 0; index < nodes.size(); index++) {
            WorkflowNode node = nodes.get(index); var source = plan.sources().get(index);
            if (!node.key().equals(source.key()) || !node.runId().equals(source.runId())
                    || !node.workspace().equals(source.workspace()) || !node.baseCommit().equals(plan.baseCommit())) {
                throw conflict("A workflow attempt or workspace changed; review a fresh integration preview");
            }
            Path path = Path.of(source.workspace());
            var snapshot = WorkflowGitEvidence.snapshot(path, plan.baseCommit());
            if (!snapshot.sha256().equals(source.snapshotSha256()) || !snapshot.headCommit().equals(source.headCommit())
                    || !snapshot.branch().equals(source.branch())) throw conflict("Worker output changed; review a fresh integration preview");
            git.requirePolicy(path);
            if (!git.configuration(path).equals(source.configurationSha256())) throw conflict("Source Git configuration changed after review");
        }
        verifyTarget(git, plan);
        if (plan.resultHead() == null || !plan.conflicts().isEmpty()) throw conflict("Resolve integration conflicts and create a fresh preview before applying");
        git.ancestor(Path.of(plan.targetWorkspace()), plan.targetHead(), plan.resultHead());
    }

    /** Caller must persist APPLYING and its workspace reservation before entering this method. */
    static void apply(WorkflowIntegration plan) {
        Runner git = new Runner();
        Path path = Path.of(plan.targetWorkspace());
        var before = verifyTarget(git, plan);
        if (!plan.targetHead().equals(plan.resultHead())) {
            // read-tree refuses conflicting local index/worktree changes. CAS then binds the branch update to the reviewed old HEAD.
            git.checked(path, null, Instant.now(), true, "read-tree", "-m", "-u", plan.targetHead(), plan.resultHead());
            if (!git.text(path, "symbolic-ref", "--quiet", "HEAD").strip().equals(plan.targetBranch())) {
                throw conflict("Target branch changed during integration; manual target reconciliation is required");
            }
            git.checked(path, null, Instant.now(), true, "update-ref", "--no-deref", "-m", "EX Pilot reviewed workflow integration " + plan.id(),
                    plan.targetBranch(), plan.resultHead(), plan.targetHead());
        }
        var after = WorkflowGitEvidence.snapshot(path, plan.baseCommit());
        if (!after.headCommit().equals(plan.resultHead()) || !after.branch().equals(plan.targetBranch())
                || !after.identity().equals(before.identity()) || !after.commonDirectory().equals(before.commonDirectory())
                || !after.gitDirectory().equals(before.gitDirectory())) {
            throw conflict("The integration target identity or result changed; manual reconciliation is required");
        }
        git.requireClean(path);
        git.requirePolicy(path);
        if (!git.configuration(path).equals(plan.targetConfigurationSha256())) throw conflict("Target Git configuration changed during integration");
    }

    static String observeTarget(WorkflowIntegration plan) {
        Runner git = new Runner(); Path path = Path.of(plan.targetWorkspace());
        git.requirePolicy(path);
        String head = git.text(path, "rev-parse", "--verify", "HEAD^{commit}").strip();
        String branch = git.text(path, "symbolic-ref", "--quiet", "HEAD").strip();
        String status = git.text(path, "status", "--porcelain=v1", "-z", "--untracked-files=all", "--ignored=matching");
        return "Observed target HEAD " + head + "; branch " + branch + "; "
                + (status.isEmpty() ? "index and checkout clean" : "local changes or ignored files remain")
                + "; status SHA-256 " + WorkflowGitEvidence.digest(status) + ". No operation was replayed and no file was reset.";
    }

    private static WorkflowGitEvidence.Snapshot verifyTarget(Runner git, WorkflowIntegration plan) {
        Path path = Path.of(plan.targetWorkspace());
        var current = WorkflowGitEvidence.snapshot(path, plan.baseCommit());
        if (!current.sha256().equals(plan.targetSnapshotSha256()) || !current.headCommit().equals(plan.targetHead())
                || !current.branch().equals(plan.targetBranch())) throw conflict("The target changed; review a fresh integration preview");
        git.requireClean(path); git.requirePolicy(path);
        if (!git.configuration(path).equals(plan.targetConfigurationSha256())) throw conflict("Target Git configuration changed after review");
        return current;
    }

    private static void requireTarget(ManagedWorktree target, WorkflowGitEvidence.Snapshot snapshot) {
        if (!snapshot.workspace().equals(target.workspace()) || !snapshot.branch().equals("refs/heads/" + target.branch())
                || !snapshot.commonDirectory().equals(target.commonDirectory())) throw conflict("The integration target Git identity changed");
    }

    private static void requireUnchanged(WorkflowGitEvidence.Snapshot before, WorkflowGitEvidence.Snapshot after) {
        if (!before.equals(after)) throw conflict("Workspace files, HEAD or index changed during integration preview");
    }

    private static List<WorkflowNode> ordered(Workflow workflow) {
        Map<String, WorkflowNode> nodes = new LinkedHashMap<>(); workflow.nodes().forEach(node -> nodes.put(node.key(), node));
        List<WorkflowNode> ordered = new ArrayList<>(); Set<String> visited = new HashSet<>();
        for (WorkflowNode node : workflow.nodes()) visit(node, nodes, visited, ordered);
        return ordered;
    }
    private static void visit(WorkflowNode node, Map<String, WorkflowNode> nodes, Set<String> visited, List<WorkflowNode> ordered) {
        if (!visited.add(node.key())) return;
        for (String dependency : node.dependsOn()) visit(Objects.requireNonNull(nodes.get(dependency)), nodes, visited, ordered);
        ordered.add(node);
    }

    private record Result(int exit, String output) { }

    private static final class Runner {
        private final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
        private boolean cleanupUnconfirmed;

        String snapshot(Path path, WorkflowGitEvidence.Snapshot source, Instant now, UUID id, String key) {
            Path temporary = null;
            try {
                var current = WorkflowGitEvidence.snapshot(path, source.headCommit());
                temporary = Files.createTempDirectory("execvori-integration-index-");
                Path index = temporary.resolve("index");
                checked(path, index, now, true, "read-tree", source.headCommit());
                Set<String> headPaths = Set.copyOf(zero(text(path, "ls-tree", "-r", "--name-only", "-z", source.headCommit())));
                List<String> changed = current.changes().stream()
                        .filter(change -> !change.kind().equals("DELETED") || headPaths.contains(change.path()))
                        .map(WorkflowGitEvidence.ChangedPath::path).toList();
                if (!changed.isEmpty()) {
                    Path paths = temporary.resolve("paths");
                    Files.writeString(paths, String.join("\0", changed) + "\0", StandardCharsets.UTF_8);
                    checked(path, index, now, true, "add", "--all", "--pathspec-from-file=" + paths, "--pathspec-file-nul");
                }
                String tree = checked(path, index, now, true, "write-tree").strip();
                if (tree.equals(text(path, "rev-parse", source.headCommit() + "^{tree}").strip())) return source.headCommit();
                return commit(path, tree, List.of(source.headCommit()), now, "EX Pilot worker snapshot " + id + " / " + key);
            } catch (IOException failed) { throw conflict("Cannot create the private integration index"); }
            finally {
                if (temporary != null && !cleanupUnconfirmed) {
                    for (String file : List.of("index", "index.lock", "paths")) {
                        try { Files.deleteIfExists(temporary.resolve(file)); } catch (IOException ignored) { }
                    }
                    try { Files.deleteIfExists(temporary); } catch (IOException ignored) { }
                }
            }
        }

        String commit(Path path, String tree, List<String> parents, Instant now, String message) {
            List<String> args = new ArrayList<>(List.of("commit-tree", tree));
            for (String parent : parents.stream().distinct().toList()) args.addAll(List.of("-p", parent));
            args.addAll(List.of("-m", message));
            String commit = checked(path, null, now, true, args.toArray(String[]::new)).strip();
            if (!isCommit(commit)) throw conflict("Git did not return an exact integration commit");
            return commit;
        }

        void requireClean(Path path) {
            if (!text(path, "status", "--porcelain=v1", "-z", "--untracked-files=all", "--ignored=matching").isEmpty()) {
                throw conflict("The integration target must have a clean index and checkout, including untracked and ignored files");
            }
        }

        void ancestor(Path path, String base, String head) {
            if (!isAncestor(path, base, head)) {
                throw conflict("Integration requires the common base and reviewed target to remain ancestors of the selected commits");
            }
        }

        boolean isAncestor(Path path, String base, String head) {
            int exit = run(path, null, Instant.now(), false, "merge-base", "--is-ancestor", base, head).exit();
            if (exit != 0 && exit != 1) throw conflict("Git could not establish reviewed integration ancestry");
            return exit == 0;
        }

        String configuration(Path path) { return WorkflowGitEvidence.digest(text(path, "config", "--null", "--list", "--show-origin")); }

        void requirePolicy(Path path) {
            if (run(path, null, Instant.now(), false, "config", "--get-regexp", "^(filter\\..*\\.(clean|smudge|process)|merge\\..*\\.driver|extensions\\.partialclone|remote\\..*\\.promisor)$").exit() != 1) {
                throw conflict("Integration requires a complete local repository without external Git filters or merge drivers");
            }
            for (String setting : List.of("commit.gpgsign", "merge.gpgsign", "merge.verifySignatures")) {
                Result value = run(path, null, Instant.now(), false, "config", "--bool", "--get", setting);
                if (value.exit() != 1 && (value.exit() != 0 || !value.output().strip().equals("false"))) {
                    throw conflict("Configured Git signing or signature verification requires your own Git client; integration will not bypass it");
                }
            }
            Result configured = run(path, null, Instant.now(), false, "config", "--path", "--get", "core.hooksPath");
            Path hooks;
            if (configured.exit() == 1) hooks = Path.of(text(path, "rev-parse", "--path-format=absolute", "--git-common-dir").strip()).resolve("hooks");
            else if (configured.exit() == 0 && !configured.output().isBlank()) {
                hooks = Path.of(configured.output().stripTrailing()); if (!hooks.isAbsolute()) hooks = path.resolve(hooks);
            } else throw conflict("Cannot verify effective Git hook policy");
            if (!Files.isDirectory(hooks)) {
                if (Files.notExists(hooks) || Files.exists(hooks, LinkOption.NOFOLLOW_LINKS)) return;
                throw conflict("Cannot inspect the effective Git hook directory");
            }
            try (var entries = Files.list(hooks)) {
                if (entries.anyMatch(file -> !file.getFileName().toString().endsWith(".sample") && Files.isRegularFile(file) && Files.isExecutable(file))) {
                    throw conflict("Active Git hooks require your own Git client; integration will not execute or bypass them");
                }
            } catch (IOException failed) { throw conflict("Cannot inspect the effective Git hook directory"); }
        }

        String text(Path path, String... args) { return checked(path, null, Instant.now(), false, args); }
        String checked(Path path, Path index, Instant now, boolean protectHooks, String... args) {
            Result result = run(path, index, now, protectHooks, args);
            if (result.exit() != 0) throw conflict("Git refused the integration operation; inspect its repository, target index and files");
            return result.output();
        }

        Result run(Path path, Path index, Instant now, boolean protectHooks, String... args) {
            if (System.nanoTime() >= deadline) throw conflict("Integration exceeded its bounded operation deadline");
            Process process = null; OwnedGitProcess owned = null; Thread reader = null; Path hooks = null;
            try {
                List<String> argv = new ArrayList<>(List.of("git", "--no-optional-locks", "--literal-pathspecs", "-c", "core.fsmonitor=false",
                        "-c", "submodule.recurse=false", "-c", "checkout.workers=1"));
                if (protectHooks) { hooks = Files.createTempDirectory("execvori-integration-hooks-"); argv.addAll(List.of("-c", "core.hooksPath=" + hooks)); }
                argv.addAll(List.of("-C", path.toString())); argv.addAll(List.of(args));
                ProcessBuilder builder = new ProcessBuilder(argv).directory(path.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
                for (String variable : List.of("GIT_DIR", "GIT_WORK_TREE", "GIT_COMMON_DIR", "GIT_INDEX_FILE", "GIT_OBJECT_DIRECTORY",
                        "GIT_ALTERNATE_OBJECT_DIRECTORIES", "GIT_NAMESPACE", "GIT_EXTERNAL_DIFF", "GIT_DIFF_OPTS")) builder.environment().remove(variable);
                builder.environment().put("GIT_OPTIONAL_LOCKS", "0"); builder.environment().put("GIT_TERMINAL_PROMPT", "0"); builder.environment().put("GIT_NO_LAZY_FETCH", "1");
                builder.environment().put("GIT_AUTHOR_NAME", "EX Pilot Integration"); builder.environment().put("GIT_AUTHOR_EMAIL", "integration@execvori.invalid");
                builder.environment().put("GIT_COMMITTER_NAME", "EX Pilot Integration"); builder.environment().put("GIT_COMMITTER_EMAIL", "integration@execvori.invalid");
                builder.environment().put("GIT_AUTHOR_DATE", now.getEpochSecond() + " +0000"); builder.environment().put("GIT_COMMITTER_DATE", now.getEpochSecond() + " +0000");
                if (index != null) builder.environment().put("GIT_INDEX_FILE", index.toString());
                process = builder.start(); owned = new OwnedGitProcess(process); process.getOutputStream().close();
                var input = process.getInputStream(); AtomicReference<byte[]> bytes = new AtomicReference<>();
                reader = Thread.ofPlatform().daemon().name("git-integration-output").start(() -> {
                    try (input) { bytes.set(input.readNBytes(OUTPUT_LIMIT + 1)); } catch (IOException ignored) { }
                });
                long remaining = Math.max(1, Math.min(TimeUnit.SECONDS.toMillis(30), TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())));
                if (!owned.waitFor(remaining, TimeUnit.MILLISECONDS)) throw conflict("Integration Git process timed out; an application intent requires manual reconciliation");
                reader.join(1000);
                if (reader.isAlive() || bytes.get() == null || bytes.get().length > OUTPUT_LIMIT) throw conflict("Integration Git output exceeded its bound");
                String output = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.get())).toString();
                return new Result(process.exitValue(), output);
            } catch (IOException failed) { throw conflict("Integration requires accessible Git and UTF-8 repository paths"); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw conflict("Integration was interrupted; an application intent requires manual reconciliation"); }
            finally {
                boolean confirmed = OwnedGitProcess.stop(owned, process);
                if (reader != null && reader.isAlive()) reader.interrupt();
                if (confirmed && hooks != null) try { Files.deleteIfExists(hooks); } catch (IOException ignored) { }
                if (!confirmed) {
                    cleanupUnconfirmed = true;
                    throw conflict("Integration Git process cleanup is unconfirmed; temporary integration data was retained. Inspect owned processes before retry or reconciliation");
                }
            }
        }
    }

    private static boolean isCommit(String value) { return value.matches("[a-f0-9]{40}|[a-f0-9]{64}"); }
    private static List<String> zero(String value) {
        if (value.isEmpty()) return List.of();
        if (!value.endsWith("\0")) throw conflict("Git returned an incomplete integration path inventory");
        return Arrays.asList(value.substring(0, value.length() - 1).split("\0", -1));
    }
    private static WorktreeConflictException conflict(String message) { return new WorktreeConflictException(message); }
}
