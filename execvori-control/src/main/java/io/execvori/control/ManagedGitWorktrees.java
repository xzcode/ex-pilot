package io.execvori.control;

import io.execvori.domain.ManagedWorktree;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Bounded, direct-argv Git operations. No fetch, shell, forced checkout or branch deletion. */
final class ManagedGitWorktrees {
    private static final int MAX_OUTPUT = 4 * 1024 * 1024;
    private static final String LOCK_PREFIX = "Execvori managed worktree ";

    private ManagedGitWorktrees() { }

    record Prepared(Path destination, String branch, String baseCommit, Path commonDirectory) { }

    static Prepared prepare(Path root, String workspace, String branch, String baseRef) {
        GitWorktrees.inspect(root);
        Path destination;
        try {
            destination = Path.of(workspace).normalize();
            if (!destination.isAbsolute() || destination.getParent() == null || controls(workspace)
                    || !destination.getParent().toRealPath().equals(destination.getParent())
                    || !Files.notExists(destination, LinkOption.NOFOLLOW_LINKS)) {
                throw conflict("Choose a new absolute directory under an existing canonical parent; symlink parents are not accepted");
            }
        } catch (IOException invalid) {
            throw conflict("The destination parent must be an accessible existing directory");
        }
        if (destination.startsWith(root) || root.startsWith(destination)) {
            throw conflict("A managed worktree must be outside the source checkout");
        }
        if (branch == null || branch.isBlank() || branch.length() > 256 || branch.startsWith("-") || controls(branch)
                || !run(root, "check-ref-format", "--branch", branch).text().strip().equals(branch)) {
            throw new IllegalArgumentException("branch must be an explicit valid new Git branch name");
        }
        Result existing = runAllowFailure(root, "show-ref", "--verify", "--quiet", "refs/heads/" + branch);
        if (existing.exitCode() != 1) throw conflict("The branch already exists or Git could not establish that it is new");
        String ref = baseRef == null ? "HEAD" : baseRef;
        if (ref.isBlank() || ref.length() > 1024 || controls(ref)) throw new IllegalArgumentException("baseRef must identify a commit");
        String commit = run(root, "rev-parse", "--verify", "--end-of-options", ref + "^{commit}").text().strip();
        if (!commit.matches("[0-9a-f]{40}|[0-9a-f]{64}")) throw conflict("The base reference does not identify a commit");
        // A checkout can invoke configured smudge/process filters. Do not execute repository-supplied
        // programs or silently change an operator's required filter semantics.
        Result filters = runAllowFailure(root, "config", "--get-regexp", "^filter\\..*\\.(smudge|process)$");
        if (filters.exitCode() != 1) {
            throw conflict("Managed checkout is unavailable while Git checkout filters are configured; create this worktree with your own Git client");
        }
        Path common = commonDirectory(root);
        requireNoActiveHooks(root, common);
        return new Prepared(destination, branch, commit, common);
    }

    static void create(Path root, ManagedWorktree worktree) {
        requireCommonDirectory(root, worktree);
        Path destination = Path.of(worktree.workspace());
        if (!Files.notExists(destination, LinkOption.NOFOLLOW_LINKS)) throw conflict("The worktree destination now exists");
        // Git's own lock carries our durable ID even if the server stops between Git and SQLite commits.
        run(root, "worktree", "add", "--lock", "--reason", LOCK_PREFIX + worktree.id(), "-b", worktree.branch(),
                "--", worktree.workspace(), worktree.baseCommit());
        verifyOwned(root, worktree);
    }

    static void verifyOwned(Path root, ManagedWorktree worktree) {
        requireCommonDirectory(root, worktree);
        Path target = Path.of(worktree.workspace());
        try {
            if (!Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS) || !target.toRealPath().equals(target)) {
                throw conflict("The managed directory was moved or replaced; automatic cleanup is refused");
            }
            GitWorktrees.Entry entry = registered(root, target);
            if (entry == null || entry.bare() || entry.detached()
                    || !("refs/heads/" + worktree.branch()).equals(entry.branch())) {
                throw conflict("Git no longer associates this checkout with its recorded branch");
            }
            Path marker = target.resolve(".git");
            if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS) || Files.size(marker) > 8192) {
                throw conflict("The worktree Git pointer is missing or was replaced");
            }
            String pointer = Files.readString(marker, StandardCharsets.UTF_8).stripTrailing();
            if (!pointer.startsWith("gitdir: ")) throw conflict("The worktree Git pointer is not recognized");
            Path gitDirectory = Path.of(pointer.substring(8));
            if (!gitDirectory.isAbsolute()) gitDirectory = target.resolve(gitDirectory);
            gitDirectory = gitDirectory.toRealPath();
            Path expectedParent = Path.of(worktree.commonDirectory()).resolve("worktrees").toRealPath();
            if (!expectedParent.equals(gitDirectory.getParent())) throw conflict("The worktree metadata is outside its recorded repository");
            Path backlink = gitDirectory.resolve("gitdir");
            Path lock = gitDirectory.resolve("locked");
            if (!Files.isRegularFile(backlink, LinkOption.NOFOLLOW_LINKS) || Files.size(backlink) > 8192
                    || !Path.of(Files.readString(backlink, StandardCharsets.UTF_8).stripTrailing()).normalize().equals(marker)) {
                throw conflict("The worktree metadata no longer points to its recorded checkout");
            }
            Path owner = gitDirectory.resolve("execvori-owner");
            boolean hasOwner = Files.isRegularFile(owner, LinkOption.NOFOLLOW_LINKS) && Files.size(owner) < 1024
                    && worktree.id().toString().equals(Files.readString(owner, StandardCharsets.UTF_8).stripTrailing());
            boolean hasLock = Files.isRegularFile(lock, LinkOption.NOFOLLOW_LINKS) && Files.size(lock) < 1024
                    && (LOCK_PREFIX + worktree.id()).equals(Files.readString(lock, StandardCharsets.UTF_8).stripTrailing());
            if (!hasLock && !(hasOwner && worktree.state() == ManagedWorktree.State.RECOVERY_REQUIRED
                    && Files.notExists(lock, LinkOption.NOFOLLOW_LINKS))) {
                throw conflict("The worktree ownership lock changed; verify it manually before reconciliation");
            }
            if (!hasOwner) {
                if (!Files.notExists(owner, LinkOption.NOFOLLOW_LINKS)) throw conflict("The worktree ownership marker was replaced");
                // The Git lock proves ownership before the marker is created. This additional marker
                // survives a crash between our unlock and Git's remove, allowing explicit reconciliation.
                Files.writeString(owner, worktree.id().toString(), StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
            }
            if (!hasLock) run(root, "worktree", "lock", "--reason", LOCK_PREFIX + worktree.id(), "--", worktree.workspace());
        } catch (IOException invalid) {
            throw conflict("Cannot verify the worktree ownership metadata; no files were removed");
        }
    }

    static boolean missing(Path root, ManagedWorktree worktree) {
        requireCommonDirectory(root, worktree);
        Path target = Path.of(worktree.workspace());
        return Files.notExists(target, LinkOption.NOFOLLOW_LINKS) && registered(root, target) == null;
    }

    static void requireClean(ManagedWorktree worktree) {
        Path target = Path.of(worktree.workspace());
        String flags = run(target, "ls-files", "-v", "-z").text();
        for (String entry : flags.split("\u0000")) {
            if (!entry.isEmpty() && (Character.isLowerCase(entry.charAt(0)) || entry.charAt(0) == 'S')) {
                throw conflict("Clear assume-unchanged or skip-worktree flags and inspect local changes before removal");
            }
        }
        if (!run(target, "status", "--porcelain=v1", "-z", "--untracked-files=all", "--ignored=matching").text().isEmpty()) {
            throw conflict("Commit or move all changed, untracked and ignored files before removing this worktree");
        }
    }

    static void remove(Path root, ManagedWorktree worktree) {
        verifyOwned(root, worktree);
        requireClean(worktree);
        run(root, "worktree", "unlock", "--", worktree.workspace());
        try {
            // No --force: Git performs its own final cleanliness/submodule checks. The branch is retained.
            run(root, "worktree", "remove", "--", worktree.workspace());
            if (!missing(root, worktree)) throw conflict("Git did not confirm complete worktree removal");
        } catch (RuntimeException failure) {
            // Preserve ownership after an ordinary Git refusal, without writing or deleting user files.
            if (Files.isDirectory(Path.of(worktree.workspace()), LinkOption.NOFOLLOW_LINKS)
                    && registered(root, Path.of(worktree.workspace())) != null) {
                try { run(root, "worktree", "lock", "--reason", LOCK_PREFIX + worktree.id(), "--", worktree.workspace()); }
                catch (RuntimeException ignored) { }
            }
            throw failure;
        }
    }

    private static GitWorktrees.Entry registered(Path root, Path target) {
        return GitWorktrees.inspect(root).stream().filter(entry -> Path.of(entry.path()).normalize().equals(target)).findFirst().orElse(null);
    }

    private static Path commonDirectory(Path root) {
        try {
            Path common = Path.of(run(root, "rev-parse", "--path-format=absolute", "--git-common-dir").text().strip());
            if (!common.isAbsolute()) throw conflict("Git did not report an absolute repository metadata path");
            return common.toRealPath();
        } catch (IOException invalid) {
            throw conflict("Git repository metadata is not accessible");
        }
    }

    private static void requireCommonDirectory(Path root, ManagedWorktree worktree) {
        if (!commonDirectory(root).equals(Path.of(worktree.commonDirectory()))) {
            throw conflict("The source repository identity changed; automatic worktree operations are refused");
        }
    }

    private static void requireNoActiveHooks(Path root, Path common) {
        // Read the effective value without our execution-only override. `git config --get` does
        // not execute hooks. Preserve operator policies by refusing, rather than skipping, active hooks.
        Result configured = runAllowFailure(root, false, "config", "--path", "--get", "core.hooksPath");
        Path hooks;
        if (configured.exitCode() == 1) {
            hooks = common.resolve("hooks");
        } else if (configured.exitCode() == 0 && !configured.text().isBlank()) {
            hooks = Path.of(configured.text().stripTrailing());
            if (!hooks.isAbsolute()) hooks = root.resolve(hooks);
        } else {
            throw conflict("Cannot verify Git hook policy; create this worktree with your own Git client");
        }
        if (!Files.isDirectory(hooks)) {
            if (Files.notExists(hooks) || Files.exists(hooks)) return;
            throw conflict("The Git hook directory is not accessible");
        }
        try (var entries = Files.list(hooks)) {
            if (entries.anyMatch(path -> !path.getFileName().toString().endsWith(".sample")
                    && !Files.isDirectory(path) && Files.isExecutable(path))) {
                throw conflict("Active Git hooks require your own Git client to create this worktree; managed checkout will not execute or bypass them");
            }
        } catch (IOException invalid) {
            throw conflict("Cannot inspect the effective Git hook directory");
        }
    }

    private static Result run(Path root, String... args) {
        Result result = runAllowFailure(root, args);
        if (result.exitCode() != 0) throw conflict("Git refused the worktree operation; inspect its branch, files and repository state");
        return result;
    }

    private static Result runAllowFailure(Path root, String... args) {
        return runAllowFailure(root, true, args);
    }

    private static Result runAllowFailure(Path root, boolean protectHooks, String... args) {
        Process process = null;
        Thread reader = null;
        Path emptyHooks = null;
        try {
            emptyHooks = Files.createTempDirectory("execvori-git-hooks-");
            var command = new ArrayList<>(List.of("git", "--no-optional-locks", "-c", "core.fsmonitor=false",
                    "-c", "submodule.recurse=false", "-c", "checkout.workers=1"));
            if (protectHooks) command.addAll(List.of("-c", "core.hooksPath=" + emptyHooks));
            command.addAll(List.of("-C", root.toString()));
            command.addAll(List.of(args));
            ProcessBuilder builder = new ProcessBuilder(command).directory(root.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
            for (String key : List.of("GIT_DIR", "GIT_WORK_TREE", "GIT_COMMON_DIR", "GIT_INDEX_FILE",
                    "GIT_OBJECT_DIRECTORY", "GIT_ALTERNATE_OBJECT_DIRECTORIES", "GIT_NAMESPACE")) builder.environment().remove(key);
            builder.environment().put("GIT_OPTIONAL_LOCKS", "0");
            builder.environment().put("GIT_TERMINAL_PROMPT", "0");
            process = builder.start();
            process.getOutputStream().close();
            var input = process.getInputStream();
            AtomicReference<byte[]> data = new AtomicReference<>();
            reader = Thread.ofVirtual().start(() -> {
                try (input) { data.set(input.readNBytes(MAX_OUTPUT + 1)); }
                catch (IOException ignored) { }
            });
            if (!process.waitFor(45, TimeUnit.SECONDS)) throw conflict("Git exceeded the operation deadline; reconcile the recorded worktree before further use");
            reader.join(1000);
            byte[] bytes = data.get();
            if (reader.isAlive() || bytes == null || bytes.length > MAX_OUTPUT) throw conflict("Git exceeded the operation output limit");
            return new Result(process.exitValue(), new String(bytes, StandardCharsets.UTF_8));
        } catch (IOException failure) {
            throw conflict("An accessible Git installation and repository are required for managed worktrees");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw conflict("Git operation was interrupted; reconcile the recorded worktree before further use");
        } finally {
            boolean cleanupUnconfirmed = false;
            if (process != null) {
                boolean interrupted = Thread.interrupted();
                try {
                    var descendants = process.descendants().toList();
                    descendants.forEach(ProcessHandle::destroyForcibly);
                    if (process.isAlive()) process.destroyForcibly();
                    try { process.waitFor(3, TimeUnit.SECONDS); }
                    catch (InterruptedException signal) { interrupted = true; }
                    cleanupUnconfirmed = process.isAlive() || descendants.stream().anyMatch(ProcessHandle::isAlive);
                } finally {
                    if (interrupted) Thread.currentThread().interrupt();
                }
            }
            if (reader != null && reader.isAlive()) reader.interrupt();
            if (emptyHooks != null) {
                try { Files.deleteIfExists(emptyHooks); } catch (IOException ignored) { }
            }
            if (cleanupUnconfirmed) {
                throw conflict("Git process cleanup is unconfirmed; check the interrupted operation and its children before reconciliation");
            }
        }
    }

    private static boolean controls(String value) { return value.chars().anyMatch(Character::isISOControl); }
    private static WorktreeConflictException conflict(String message) { return new WorktreeConflictException(message); }
    private record Result(int exitCode, String text) { }
}
