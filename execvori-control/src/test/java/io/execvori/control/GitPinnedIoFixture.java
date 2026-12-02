package io.execvori.control;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Actual Git I/O from a synchronized virtual caller with one deliberately occupied carrier. */
public final class GitPinnedIoFixture {
    private GitPinnedIoFixture() { }

    public static void main(String[] arguments) throws Exception {
        Path temporary = Path.of(arguments[0]).toRealPath();
        Path root = Files.createDirectory(temporary.resolve("repository")).toRealPath();
        git(root, temporary, "init", "--quiet", "--template=");
        Files.writeString(root.resolve("seed.txt"), "seed\n");
        git(root, temporary, "add", "seed.txt");
        git(root, temporary, "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
                "commit", "--quiet", "-m", "seed");
        String head = git(root, temporary, "rev-parse", "HEAD").strip();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Object gate = new Object();
        Thread caller = Thread.ofVirtual().start(() -> {
            synchronized (gate) {
                try {
                    if (GitWorktrees.inspect(root).stream().noneMatch(GitWorktrees.Entry::current))
                        throw new AssertionError("Current checkout was not observed");
                    var prepared = ManagedGitWorktrees.prepare(root, temporary.resolve("managed").toString(), "pinned", head);
                    if (!head.equals(prepared.baseCommit())) throw new AssertionError("Prepared base changed");
                    if (!prepared.commonDirectory().toString().equals(WorkflowGitEvidence.requireCleanBase(root, head)))
                        throw new AssertionError("Evidence repository identity changed");
                } catch (Throwable error) { failure.set(error); }
            }
        });
        caller.join(15000);
        if (caller.isAlive()) throw new AssertionError("Pinned Git caller did not finish");
        if (failure.get() != null) throw new AssertionError("Pinned Git I/O failed", failure.get());
        System.out.println("PINNED_GIT_IO_PASSED");
    }

    private static String git(Path root, Path temporary, String... arguments) throws Exception {
        List<String> command = new ArrayList<>(List.of("git", "-C", root.toString()));
        command.addAll(List.of(arguments));
        Path output = temporary.resolve("git-setup.log");
        Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            if (!process.waitFor(5, TimeUnit.SECONDS)) throw new AssertionError("Fixture Git setup timed out");
            String text = Files.readString(output);
            if (process.exitValue() != 0) throw new AssertionError("Fixture Git setup failed: " + text);
            return text;
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                if (!process.waitFor(3, TimeUnit.SECONDS)) throw new AssertionError("Fixture setup cleanup was not confirmed");
            }
        }
    }
}
