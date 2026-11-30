package io.execvori.control;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitWorktreesTest {
    @TempDir Path directory;

    @Test void readsRealLinkedWorktreesWithoutChangingFiles() throws Exception {
        Path root = Files.createDirectory(directory.resolve("primary repo")).toRealPath();
        git(root, "init");
        git(root, "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid", "commit", "--allow-empty", "-m", "seed");
        Path linked = directory.resolve("linked workspace");
        git(root, "worktree", "add", "--detach", linked.toString());
        git(root, "worktree", "lock", linked.toString());
        List<GitWorktrees.Entry> entries = GitWorktrees.inspect(root);
        assertEquals(2, entries.size());
        assertTrue(entries.stream().anyMatch(e -> e.current() && e.branch() != null));
        assertTrue(entries.stream().anyMatch(e -> e.detached() && e.locked() && !e.current()));
        assertTrue(GitWorktrees.inspect(linked.toRealPath()).stream().anyMatch(e -> e.current() && e.detached()));
        Path nested = Files.createDirectory(root.resolve("nested"));
        assertThrows(IllegalArgumentException.class, () -> GitWorktrees.inspect(nested));
        assertTrue(Files.isDirectory(linked));
    }

    @Test void rejectsMalformedOrUnrelatedMetadata() {
        String path = directory.toAbsolutePath().toString();
        String sha = "a".repeat(40);
        assertThrows(IllegalArgumentException.class, () -> GitWorktrees.parse("worktree " + path + "\0HEAD " + sha, directory));
        assertThrows(IllegalArgumentException.class, () -> GitWorktrees.parse("worktree " + path + "\0HEAD " + sha + "\0\0", directory.resolve("other")));
    }

    private static void git(Path root, String... args) throws Exception {
        var command = new java.util.ArrayList<>(List.of("git", "-C", root.toString()));
        command.addAll(List.of(args));
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        assertTrue(p.waitFor(10, TimeUnit.SECONDS));
        assertEquals(0, p.exitValue(), new String(p.getInputStream().readAllBytes()));
    }
}
