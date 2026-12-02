package io.execvori.runtime.spi.process;

import static org.junit.jupiter.api.Assertions.*;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(20)
class ProcessAncestryTest {
    @Test void delayedJavaExitNotificationDoesNotTurnADeadRootIntoUnknownOwnership() {
        FakeHandle root = handle(100, 20), unrelated = handle(101, 10);
        root.children.add(unrelated); unrelated.parent = root; root.alive = false;
        FakeProcess process = new FakeProcess(root);
        process.cachedAlive = true; // ProcessImpl's reaper has not set hasExited yet.
        ProcessAncestry tree = new ProcessAncestry(process);
        tree.observe(); tree.destroyDescendants(true);
        assertEquals(0, root.enumerations);
        assertEquals(0, unrelated.kills);
        assertTrue(tree.descendantsStopped());
        assertFalse(tree.hasUnconfirmedDescendants());
    }

    @Test void exitDuringInfoQueryDoesNotBecomePermanentUnknownOwnership() {
        FakeHandle root = handle(100, 10), child = handle(101, 20);
        root.children.add(child); child.parent = root;
        ProcessAncestry tree = new ProcessAncestry(new FakeProcess(root));
        root.onInfo = () -> { root.alive = false; throw new IllegalStateException("Process info unavailable"); };

        tree.observe(); tree.destroyDescendants(true); tree.observe();

        assertFalse(root.alive);
        assertEquals(0, root.enumerations, "A failed query followed by a confirmed exit must not enumerate the old PID");
        assertEquals(0, root.kills);
        assertEquals(0, child.kills);
        assertTrue(tree.descendantsStopped());
        assertFalse(tree.hasUnconfirmedDescendants());
        assertEquals(new ProcessAncestry.Diagnostic(false, ProcessAncestry.UnknownOwnershipReason.NONE, 0, 0), tree.diagnostics());
    }

    @Test void liveInstanceInfoQueryFailureRemainsUnknownAndNeverAuthorizesAKill() {
        FakeHandle root = handle(100, 10), child = handle(101, 20);
        root.children.add(child); child.parent = root;
        ProcessAncestry tree = new ProcessAncestry(new FakeProcess(root));
        root.onInfo = () -> { throw new IllegalStateException("Process info unavailable"); };

        tree.observe(); tree.destroyDescendants(true);

        assertTrue(root.alive);
        assertEquals(0, root.enumerations, "An exception without a confirmed exit cannot establish ownership");
        assertEquals(0, root.kills);
        assertEquals(0, child.kills);
        assertTrue(tree.hasUnconfirmedDescendants());
        var first = new ProcessAncestry.Diagnostic(true, ProcessAncestry.UnknownOwnershipReason.PARENT_QUERY_FAILED, 0, 0);
        assertEquals(first, tree.diagnostics());

        root.onInfo = () -> { };
        root.onEnumeration = () -> { throw new SecurityException("Process ancestry unavailable"); };
        tree.observe();
        assertEquals(first, tree.diagnostics(), "A later failure must not overwrite the first permanent uncertainty");
    }

    @Test void exitedRootNeverEnumeratesOrKillsHandlesWithStaleParentPid() {
        FakeHandle root = handle(100, 20), unrelated = handle(101, 10);
        root.children.add(unrelated); unrelated.parent = root; root.alive = false;
        ProcessAncestry tree = new ProcessAncestry(new FakeProcess(root));
        tree.observe(); tree.destroyDescendants(true);
        assertEquals(0, root.enumerations);
        assertEquals(0, unrelated.kills);
        assertTrue(tree.descendantsStopped());
        assertFalse(tree.hasUnconfirmedDescendants());
    }

    @Test void liveRootRejectsOlderStaleParentProcess() {
        FakeHandle root = handle(100, 20), unrelated = handle(101, 10);
        root.children.add(unrelated); unrelated.parent = root;
        ProcessAncestry tree = new ProcessAncestry(new FakeProcess(root));
        tree.observe(); tree.destroyDescendants(true);
        assertTrue(unrelated.alive);
        assertEquals(0, unrelated.kills);
        assertTrue(tree.descendantsStopped());
        assertFalse(tree.hasUnconfirmedDescendants());
    }

    @Test void rootExitDuringEnumerationNeverAuthorizesNewCandidates() {
        FakeHandle root = handle(100, 10), child = handle(101, 20);
        root.children.add(child); child.parent = root;
        root.onEnumeration = () -> root.alive = false;
        ProcessAncestry tree = new ProcessAncestry(new FakeProcess(root));
        tree.observe(); tree.destroyDescendants(true);
        assertEquals(0, child.kills);
        assertTrue(tree.hasUnconfirmedDescendants());
        assertEquals(new ProcessAncestry.Diagnostic(false, ProcessAncestry.UnknownOwnershipReason.NONE, 0, 1), tree.diagnostics());
        child.alive = false;
        assertFalse(tree.hasUnconfirmedDescendants(), "A confirmed exit clears this exact uncertain instance");
        assertEquals(new ProcessAncestry.Diagnostic(false, ProcessAncestry.UnknownOwnershipReason.NONE, 0, 0), tree.diagnostics());
    }

    @Test void alreadyExitedCandidatesDoNotMakeFastCommandsUncertain() {
        FakeHandle root = handle(100, 10), child = handle(101, 20);
        root.children.add(child); child.parent = root;
        root.onEnumeration = () -> { root.alive = false; child.alive = false; };
        ProcessAncestry tree = new ProcessAncestry(new FakeProcess(root));
        tree.observe(); tree.destroyDescendants(true);
        assertEquals(0, child.kills);
        assertTrue(tree.descendantsStopped());
        assertFalse(tree.hasUnconfirmedDescendants());
    }

    @Test void observedChildAndItsLaterChildrenRemainOwnedAfterRootExit() {
        FakeHandle root = handle(100, 10), child = handle(101, 20), grandchild = handle(102, 30);
        root.children.add(child); child.parent = root;
        ProcessAncestry tree = new ProcessAncestry(new FakeProcess(root));
        tree.observe();
        root.alive = false;
        child.children.add(grandchild); grandchild.parent = child;
        tree.observe(); tree.destroyDescendants(true);
        assertEquals(1, root.enumerations, "The dead root is not queried again");
        assertEquals(0, root.kills, "Only the caller can stop its original Process");
        assertEquals(1, child.kills);
        assertEquals(1, grandchild.kills);
        assertTrue(tree.descendantsStopped());
        assertFalse(tree.hasUnconfirmedDescendants());
    }

    @Test void missingBirthOrParentIdentityNeverGrantsKillAuthority() {
        for (boolean missingChildBirth : List.of(true, false)) {
            FakeHandle root = handle(100, 10), child = handle(101, 20);
            root.children.add(child);
            if (missingChildBirth) { child.startedAt = null; child.parent = root; }
            else { child.parent = handle(root.pid, 10); child.parent.startedAt = null; }
            ProcessAncestry tree = new ProcessAncestry(new FakeProcess(root));
            tree.observe(); tree.destroyDescendants(true);
            assertEquals(0, child.kills);
            assertTrue(tree.hasUnconfirmedDescendants());
        }
    }

    @Test void reusedPidDoesNotAuthorizeReplacementOrHideANewOwnedInstance() {
        FakeHandle root = handle(100, 10), original = handle(101, 20);
        root.children.add(original); original.parent = root;
        ProcessAncestry tree = new ProcessAncestry(new FakeProcess(root));
        tree.observe();
        original.startedAt = Instant.ofEpochSecond(30); // The PID now denotes a different instance.
        tree.destroyDescendants(true);
        assertEquals(0, original.kills);
        assertTrue(tree.descendantsStopped());

        FakeHandle newChild = handle(101, 40);
        root.children.clear(); root.children.add(newChild); newChild.parent = root;
        tree.observe(); tree.destroyDescendants(true);
        assertEquals(1, newChild.kills, "A PID-only map must not suppress a later proved child");
        assertEquals(0, original.kills);
        assertTrue(tree.descendantsStopped());
    }

    @Test void previouslyOwnedChildWithUnreadableIdentityIsNotKilledOrDeclaredStopped() {
        FakeHandle root = handle(100, 10), child = handle(101, 20);
        root.children.add(child); child.parent = root;
        ProcessAncestry tree = new ProcessAncestry(new FakeProcess(root));
        tree.observe(); root.alive = false; child.startedAt = null;
        tree.observe(); tree.destroyDescendants(true);
        assertEquals(0, child.kills);
        assertFalse(tree.descendantsStopped());
        assertTrue(tree.hasUnconfirmedDescendants());
    }

    @Test void unknownRootIdentityDoesNotAuthorizeEnumeration() {
        FakeHandle root = handle(100, 10); root.startedAt = null;
        ProcessAncestry tree = new ProcessAncestry(new FakeProcess(root));
        tree.observe(); tree.destroyDescendants(true);
        assertEquals(0, root.enumerations);
        assertEquals(0, root.kills);
        assertTrue(tree.hasUnconfirmedDescendants());
    }

    @Test void unreadableEnumerationPreventsConfirmedCleanup() {
        FakeHandle root = handle(100, 10);
        root.onEnumeration = () -> { throw new SecurityException("Process ancestry unavailable"); };
        ProcessAncestry tree = new ProcessAncestry(new FakeProcess(root));
        tree.observe(); tree.destroyDescendants(true);
        assertEquals(0, root.kills);
        assertTrue(tree.hasUnconfirmedDescendants());
    }

    @Test void actualJavaChildIsIdentifiedAndStoppedWithoutStoppingItsParent() throws Exception {
        Process process = new ProcessBuilder(command("root")).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        ProcessHandle child = null;
        try {
            BufferedReader output = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
            child = ProcessHandle.of(Long.parseLong(output.readLine())).orElseThrow();
            ProcessAncestry tree = new ProcessAncestry(process);
            tree.observe();
            assertFalse(tree.descendantsStopped());
            assertFalse(tree.hasUnconfirmedDescendants());
            tree.destroyDescendants(true);
            child.onExit().get(5, TimeUnit.SECONDS);
            assertTrue(tree.descendantsStopped());
            assertTrue(process.isAlive(), "The ancestry helper must not kill the original Process");
        } finally {
            // This handle is the exact fixture instance captured before any cleanup, never a PID-only lookup.
            if (child != null && child.isAlive()) child.destroyForcibly();
            process.destroyForcibly();
            process.waitFor(5, TimeUnit.SECONDS);
            process.getInputStream().close(); process.getOutputStream().close(); process.getErrorStream().close();
        }
    }

    private static List<String> command(String mode) {
        return List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                System.getProperty("java.class.path"), ChildFixture.class.getName(), mode);
    }

    public static final class ChildFixture {
        public static void main(String[] args) throws Exception {
            if (args[0].equals("child")) { Thread.sleep(15000); return; }
            Process child = new ProcessBuilder(command("child")).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            try {
                System.out.println(child.pid()); System.out.flush();
                System.in.read();
            } finally { child.destroyForcibly(); child.waitFor(5, TimeUnit.SECONDS); }
        }
    }

    private static FakeHandle handle(long pid, long seconds) {
        return new FakeHandle(pid, Instant.ofEpochSecond(seconds));
    }

    private static final class FakeProcess extends Process {
        private final FakeHandle handle;
        private boolean cachedAlive;
        private FakeProcess(FakeHandle handle) { this.handle = handle; }
        @Override public OutputStream getOutputStream() { return OutputStream.nullOutputStream(); }
        @Override public InputStream getInputStream() { return InputStream.nullInputStream(); }
        @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
        @Override public int waitFor() { return exitValue(); }
        @Override public int exitValue() { if (isAlive()) throw new IllegalThreadStateException(); return 0; }
        @Override public void destroy() { handle.destroy(); }
        @Override public boolean isAlive() { return cachedAlive || handle.alive; }
        @Override public ProcessHandle toHandle() { return handle; }
    }

    private static final class FakeHandle implements ProcessHandle {
        private final long pid;
        private Instant startedAt;
        private boolean alive = true;
        private FakeHandle parent;
        private final List<ProcessHandle> children = new ArrayList<>();
        private Runnable onEnumeration = () -> { };
        private Runnable onInfo = () -> { };
        private int enumerations, kills;
        private FakeHandle(long pid, Instant startedAt) { this.pid = pid; this.startedAt = startedAt; }
        @Override public long pid() { return pid; }
        @Override public Optional<ProcessHandle> parent() { return Optional.ofNullable(parent); }
        @Override public Stream<ProcessHandle> children() { enumerations++; onEnumeration.run(); return List.copyOf(children).stream(); }
        @Override public Stream<ProcessHandle> descendants() { throw new AssertionError("Do not enumerate descendants from a stale PID"); }
        @Override public Info info() {
            onInfo.run();
            return new Info() {
                @Override public Optional<String> command() { return Optional.empty(); }
                @Override public Optional<String> commandLine() { return Optional.empty(); }
                @Override public Optional<String[]> arguments() { return Optional.empty(); }
                @Override public Optional<Instant> startInstant() { return Optional.ofNullable(startedAt); }
                @Override public Optional<Duration> totalCpuDuration() { return Optional.empty(); }
                @Override public Optional<String> user() { return Optional.empty(); }
            };
        }
        @Override public CompletableFuture<ProcessHandle> onExit() { return CompletableFuture.completedFuture(this); }
        @Override public boolean supportsNormalTermination() { return true; }
        @Override public boolean destroy() { kills++; alive = false; return true; }
        @Override public boolean destroyForcibly() { return destroy(); }
        @Override public boolean isAlive() { return alive; }
        @Override public int compareTo(ProcessHandle other) { return Long.compare(pid, other.pid()); }
    }
}
