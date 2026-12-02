package io.execvori.control;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Read-only inventory of Git worktree metadata. No checkout, hooks, shell or workspace grant mutation. */
public final class GitWorktrees {
    private static final int MAX_BYTES = 1_048_576;

    private GitWorktrees() { }

    public record Entry(String path, String head, String branch, boolean detached,
                        boolean bare, boolean locked, boolean prunable, boolean current) { }

    static List<Entry> inspect(Path workspace) {
        // A directory nested inside a repository is not an authorized repository root.
        if (!Files.exists(workspace.resolve(".git"))) {
            throw new IllegalArgumentException("Worktree inventory requires an existing Git worktree root");
        }
        Process process = null;
        OwnedGitProcess owned = null;
        Thread reader = null;
        try {
            ProcessBuilder builder = new ProcessBuilder("git", "--no-optional-locks", "-C",
                    workspace.toString(), "worktree", "list", "--porcelain", "-z");
            builder.directory(workspace.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
            // Remove repository-redirection variables, preserving the operator's Git configuration
            // and mandatory trust policies (for example safe.directory).
            for (String key : List.of("GIT_DIR", "GIT_WORK_TREE", "GIT_COMMON_DIR", "GIT_INDEX_FILE",
                    "GIT_OBJECT_DIRECTORY", "GIT_ALTERNATE_OBJECT_DIRECTORIES", "GIT_NAMESPACE")) {
                builder.environment().remove(key);
            }
            builder.environment().put("GIT_OPTIONAL_LOCKS", "0");
            process = builder.start();
            owned = new OwnedGitProcess(process);
            process.getOutputStream().close();
            var input = process.getInputStream();
            AtomicReference<byte[]> data = new AtomicReference<>();
            reader = Thread.ofPlatform().daemon().name("git-inventory-output").start(() -> {
                try (input) { data.set(input.readNBytes(MAX_BYTES + 1)); }
                catch (IOException ignored) { }
            });
            if (!owned.waitFor(5, TimeUnit.SECONDS)) {
                throw new IllegalArgumentException("Git worktree inventory timed out or exceeded its output limit");
            }
            reader.join(1000);
            byte[] bytes = data.get();
            if (process.exitValue() != 0 || reader.isAlive() || bytes == null || bytes.length > MAX_BYTES) {
                throw new IllegalArgumentException("Git worktree inventory failed or exceeded its output limit");
            }
            return parse(new String(bytes, StandardCharsets.UTF_8), workspace);
        } catch (IOException failure) {
            throw new IllegalArgumentException("Git worktree inventory requires an accessible Git executable and repository");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Git worktree inventory interrupted");
        } finally {
            boolean stopped = OwnedGitProcess.stop(owned, process);
            if (reader != null && reader.isAlive()) reader.interrupt();
            if (!stopped) throw new IllegalArgumentException("Git inventory process cleanup was not confirmed; inspect its owned processes");
        }
    }

    static List<Entry> parse(String output, Path workspace) {
        // -z makes paths with spaces and line breaks unambiguous; never split on lines.
        if (!output.endsWith("\0\0")) throw invalid();
        List<Entry> result = new ArrayList<>();
        String path = null, head = null, branch = null;
        boolean detached = false, bare = false, locked = false, prunable = false;
        for (String field : output.split("\u0000", -1)) {
            if (field.isEmpty()) {
                if (path == null) continue;
                Path worktree = Path.of(path);
                if (!worktree.isAbsolute() || (!bare && (head == null || !head.matches("[0-9a-f]{40}|[0-9a-f]{64}")))) throw invalid();
                result.add(new Entry(path, head, branch, detached, bare, locked, prunable,
                        worktree.normalize().equals(workspace)));
                path = head = branch = null;
                detached = bare = locked = prunable = false;
            } else if (field.startsWith("worktree ")) {
                if (path != null) throw invalid();
                path = field.substring(9);
            } else {
                if (path == null) throw invalid();
                if (field.startsWith("HEAD ")) head = field.substring(5);
                else if (field.startsWith("branch ")) branch = field.substring(7);
                else if (field.equals("detached")) detached = true;
                else if (field.equals("bare")) bare = true;
                else if (field.equals("locked") || field.startsWith("locked ")) locked = true;
                else if (field.equals("prunable") || field.startsWith("prunable ")) prunable = true;
            }
        }
        if (result.stream().noneMatch(Entry::current)) throw invalid();
        return List.copyOf(result);
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Unexpected Git worktree metadata or workspace is not a registered worktree root");
    }
}
