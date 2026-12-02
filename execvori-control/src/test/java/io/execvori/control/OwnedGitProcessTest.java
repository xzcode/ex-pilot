package io.execvori.control;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Deterministically exercises Windows stale-parent-PID and parent-exit races without killing OS processes. */
@Timeout(10)
class OwnedGitProcessTest {
    private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");
    @TempDir Path temporary;

    @Test
    @Timeout(30)
    void gitPipesAndCleanupCompleteWhenTheOnlyVirtualCarrierIsPinned() throws Exception {
        String binary = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        String classpath = java.util.stream.Stream.of(GitPinnedIoFixture.class, GitWorktrees.class,
                        io.execvori.runtime.spi.process.ProcessAncestry.class, io.execvori.domain.Project.class)
                .map(type -> {
                    try { return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(); }
                    catch (Exception invalid) { throw new IllegalStateException(invalid); }
                }).distinct().collect(java.util.stream.Collectors.joining(java.io.File.pathSeparator));
        Path output = temporary.resolve("pinned-git.log");
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", binary).toString(),
                "-Djdk.virtualThreadScheduler.parallelism=1", "-Djdk.virtualThreadScheduler.maxPoolSize=1",
                "-cp", classpath, GitPinnedIoFixture.class.getName(), temporary.toString())
                .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(process.waitFor(20, TimeUnit.SECONDS), "Pinned Git fixture did not finish");
            assertEquals(0, process.exitValue(), Files.readString(output));
            assertTrue(Files.readString(output).contains("PINNED_GIT_IO_PASSED"));
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                assertTrue(process.waitFor(3, TimeUnit.SECONDS), "Fixture JVM cleanup was not confirmed");
            }
        }
    }

    @Test
    void exitedGitNeverEnumeratesItsReusedPidOrKillsTheForeignProcessesItWouldReturn() throws Exception {
        FakeHandle root = handle(1001, START);
        FakeHandle foreign = handle(2001, START.minusSeconds(10));
        root.alive = false; root.children = List.of(foreign);
        FakeProcess process = new FakeProcess(root);
        OwnedGitProcess owned = new OwnedGitProcess(process);
        assertTrue(owned.waitFor(1, TimeUnit.MILLISECONDS));
        assertTrue(owned.stop());
        assertEquals(0, root.enumerations);
        assertEquals(0, foreign.destroyed);
        assertEquals(0, process.destroyed);
    }

    @Test
    void liveGitDoesNotAcquireOlderOrphansThatRetainItsCurrentPidAsParent() throws Exception {
        FakeHandle root = handle(1002, START);
        FakeHandle older = handle(2002, START.minusSeconds(1));
        older.parent = root; root.children = List.of(older);
        FakeProcess process = new FakeProcess(root);
        process.onWait = () -> root.alive = false;
        OwnedGitProcess owned = new OwnedGitProcess(process);
        assertTrue(owned.waitFor(1, TimeUnit.SECONDS));
        assertTrue(owned.stop());
        assertTrue(root.enumerations > 0);
        assertEquals(0, older.destroyed);
        assertTrue(older.alive);
    }

    @Test
    void provenChildCanBeStoppedAfterGitExitsWithoutEnumeratingTheDeadRootAgain() throws Exception {
        FakeHandle root = handle(1003, START);
        FakeHandle child = handle(2003, START.plusSeconds(1));
        child.parent = root; root.children = List.of(child);
        FakeProcess process = new FakeProcess(root);
        process.onWait = () -> root.alive = false;
        OwnedGitProcess owned = new OwnedGitProcess(process);
        assertTrue(owned.waitFor(1, TimeUnit.SECONDS));
        int beforeCleanup = root.enumerations;
        assertTrue(owned.stop());
        assertEquals(beforeCleanup, root.enumerations);
        assertEquals(1, child.destroyed);
        assertFalse(child.alive);
        assertEquals(0, process.destroyed);
    }

    @Test
    void parentExitDuringEnumerationCannotGrantAuthorityOverReturnedCandidates() throws Exception {
        FakeHandle root = handle(1004, START);
        FakeHandle foreign = handle(2004, START.plusSeconds(1));
        foreign.parent = root; root.children = List.of(foreign);
        root.onEnumerate = () -> root.alive = false;
        OwnedGitProcess owned = new OwnedGitProcess(new FakeProcess(root));
        assertTrue(owned.waitFor(1, TimeUnit.SECONDS));
        assertFalse(owned.stop(), "A still-live unconfirmed candidate prevents a cleanup success claim");
        assertEquals(0, foreign.destroyed);
        assertTrue(foreign.alive);
        assertEquals(1, root.enumerations);
    }

    @Test
    void uncertainCandidateCanExitNaturallyWithinTheExistingCleanupDeadlineWithoutBeingKilled() throws Exception {
        FakeHandle root = handle(1007, START);
        FakeHandle candidate = handle(2007, START.plusSeconds(1));
        candidate.parent = root; root.children = List.of(candidate);
        root.onEnumerate = () -> root.alive = false;
        OwnedGitProcess owned = new OwnedGitProcess(new FakeProcess(root));
        assertTrue(owned.waitFor(1, TimeUnit.SECONDS));
        try (var pool = Executors.newSingleThreadExecutor()) {
            CountDownLatch started = new CountDownLatch(1);
            var cleanup = pool.submit(() -> { started.countDown(); return owned.stop(); });
            assertTrue(started.await(1, TimeUnit.SECONDS));
            try {
                assertThrows(TimeoutException.class, () -> cleanup.get(100, TimeUnit.MILLISECONDS),
                        "An uncertain live candidate must be observed within the existing cleanup budget");
                assertTrue(candidate.alive);
                assertEquals(0, candidate.destroyed, "Unconfirmed ancestry never grants kill authority");
            } finally { candidate.alive = false; }
            assertTrue(cleanup.get(4, TimeUnit.SECONDS));
            assertEquals(0, candidate.destroyed);
            assertEquals(1, root.enumerations, "An exited parent is never enumerated again");
        }
    }

    @Test
    void candidateWithoutCreationTimeIsNeverKilledAndCleanupRemainsUnconfirmed() throws Exception {
        FakeHandle root = handle(1005, START);
        FakeHandle unknown = handle(2005, null);
        unknown.parent = root; root.children = List.of(unknown);
        FakeProcess process = new FakeProcess(root);
        process.onWait = () -> root.alive = false;
        OwnedGitProcess owned = new OwnedGitProcess(process);
        assertTrue(owned.waitFor(1, TimeUnit.SECONDS));
        assertFalse(owned.stop());
        assertEquals(0, unknown.destroyed);
        assertTrue(unknown.alive);
    }

    @Test
    void timedOutOwnedGitIsStoppedAndInterruptedStatusIsPreserved() throws Exception {
        FakeHandle root = handle(1006, START);
        FakeProcess process = new FakeProcess(root);
        OwnedGitProcess owned = new OwnedGitProcess(process);
        assertFalse(owned.waitFor(0, TimeUnit.MILLISECONDS));
        Thread.currentThread().interrupt();
        try {
            assertTrue(owned.stop());
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(1, process.destroyed);
            assertFalse(root.alive);
        } finally { Thread.interrupted(); }
    }

    private static FakeHandle handle(long pid, Instant started) { return new FakeHandle(pid, started); }

    private static final class FakeProcess extends Process {
        private final FakeHandle root;
        private Runnable onWait = () -> { };
        private int destroyed;
        private final InputStream input = new ByteArrayInputStream(new byte[0]);
        private final InputStream error = new ByteArrayInputStream(new byte[0]);
        private final OutputStream output = new ByteArrayOutputStream();
        FakeProcess(FakeHandle root) { this.root = root; }
        @Override public OutputStream getOutputStream() { return output; }
        @Override public InputStream getInputStream() { return input; }
        @Override public InputStream getErrorStream() { return error; }
        @Override public int waitFor() { onWait.run(); return exitValue(); }
        @Override public boolean waitFor(long timeout, TimeUnit unit) { onWait.run(); return !root.alive; }
        @Override public int exitValue() { if (root.alive) throw new IllegalThreadStateException(); return 0; }
        @Override public void destroy() { destroyed++; root.alive = false; }
        @Override public Process destroyForcibly() { destroy(); return this; }
        @Override public boolean isAlive() { return root.alive; }
        @Override public ProcessHandle toHandle() { return root; }
    }

    private static final class FakeHandle implements ProcessHandle {
        private final long pid;
        private final Instant started;
        private volatile boolean alive = true;
        private FakeHandle parent;
        private List<FakeHandle> children = List.of();
        private Runnable onEnumerate = () -> { };
        private int enumerations, destroyed;
        FakeHandle(long pid, Instant started) { this.pid = pid; this.started = started; }
        @Override public long pid() { return pid; }
        @Override public Optional<ProcessHandle> parent() { return Optional.ofNullable(parent); }
        @Override public Stream<ProcessHandle> children() {
            enumerations++; onEnumerate.run(); return children.stream().map(child -> child);
        }
        @Override public Stream<ProcessHandle> descendants() { throw new AssertionError("Never enumerate descendants of a raw PID"); }
        @Override public Info info() {
            return new Info() {
                @Override public Optional<String> command() { return Optional.empty(); }
                @Override public Optional<String> commandLine() { return Optional.empty(); }
                @Override public Optional<String[]> arguments() { return Optional.empty(); }
                @Override public Optional<Instant> startInstant() { return Optional.ofNullable(started); }
                @Override public Optional<Duration> totalCpuDuration() { return Optional.empty(); }
                @Override public Optional<String> user() { return Optional.empty(); }
            };
        }
        @Override public CompletableFuture<ProcessHandle> onExit() {
            return alive ? new CompletableFuture<>() : CompletableFuture.completedFuture(this);
        }
        @Override public boolean supportsNormalTermination() { return true; }
        @Override public boolean destroy() { destroyed++; alive = false; return true; }
        @Override public boolean destroyForcibly() { return destroy(); }
        @Override public boolean isAlive() { return alive; }
        @Override public int compareTo(ProcessHandle other) { return Long.compare(pid, other.pid()); }
    }
}
