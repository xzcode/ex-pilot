package io.execvori.control;

import io.execvori.runtime.spi.process.ProcessAncestry;
import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bounded lifetime for a Git process launched by this controller. Child ownership is observed
 * while the original parent is alive; an exited PID is never used to discover new descendants.
 */
final class OwnedGitProcess {
    private static final long OBSERVATION_MILLIS = 50;
    private static final long CLEANUP_MILLIS = 3000;
    private final Process process;
    private final ProcessAncestry ancestry;

    OwnedGitProcess(Process process) {
        this.process = Objects.requireNonNull(process, "process");
        ancestry = new ProcessAncestry(process);
    }

    boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        while (true) {
            ancestry.observe();
            if (!process.isAlive()) return true;
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) return false;
            if (process.waitFor(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(OBSERVATION_MILLIS)), TimeUnit.NANOSECONDS)) {
                return true;
            }
        }
    }

    /** Stops only the original Process and proven child instances; unknown ownership never authorizes killing. */
    boolean stop() {
        boolean interrupted = Thread.interrupted();
        boolean failed = false;
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CLEANUP_MILLIS);
        List<Thread> closers = new ArrayList<>();
        AtomicBoolean pipeFailure = new AtomicBoolean();
        try {
            // Observe before closing pipes can make a still-running Git process exit.
            try { ancestry.observe(); }
            catch (RuntimeException unknown) { failed = true; }
            // Closing a pipe can contend with a blocked reader. It must not prevent stopping
            // the owned process, and every close shares the same bounded cleanup deadline.
            try {
                for (Closeable pipe : List.of(process.getOutputStream(), process.getInputStream(), process.getErrorStream())) {
                    // A Java 21 virtual caller can be pinned while holding the dispatch gate.
                    // Pipe cleanup must remain schedulable independently of that carrier pool.
                    closers.add(Thread.ofPlatform().daemon().name("git-pipe-close").start(() -> {
                        try { pipe.close(); }
                        catch (IOException | RuntimeException error) { pipeFailure.set(true); }
                    }));
                }
            } catch (RuntimeException unknown) { failed = true; }
            // observe() will not enumerate a dead root. Previously proven live children may
            // still be observed, so they cannot escape cleanup merely because Git exited first.
            try { ancestry.destroyDescendants(true); }
            catch (RuntimeException unknown) { failed = true; }
            try { if (process.isAlive()) process.destroyForcibly(); }
            catch (RuntimeException unknown) { failed = true; }
            while (System.nanoTime() < deadline) {
                // Unproven candidates are never kill targets, but can exit naturally within
                // this same cleanup deadline. Do not reject them before using that budget.
                if (!process.isAlive() && ancestry.descendantsStopped()
                        && !ancestry.hasUnconfirmedDescendants()) break;
                try {
                    ancestry.observe();
                    ancestry.destroyDescendants(true);
                } catch (RuntimeException unknown) { failed = true; }
                try {
                    if (process.isAlive()) process.waitFor(20, TimeUnit.MILLISECONDS);
                    else Thread.sleep(20);
                } catch (InterruptedException signal) {
                    interrupted = true;
                }
            }
            for (Thread closer : closers) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) break;
                try { closer.join(Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining))); }
                catch (InterruptedException signal) { interrupted = true; }
            }
            return !failed && !pipeFailure.get() && closers.stream().noneMatch(Thread::isAlive)
                    && !process.isAlive() && ancestry.descendantsStopped()
                    && !ancestry.hasUnconfirmedDescendants();
        } catch (RuntimeException unknown) {
            return false;
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    static boolean stop(OwnedGitProcess owned, Process original) {
        if (owned != null) return owned.stop();
        if (original == null) return true;
        // An ownership tracker failed to initialize. Only the original Process object is a
        // proven target; no PID-based discovery is permitted and cleanup remains unconfirmed.
        boolean interrupted = Thread.interrupted();
        try {
            if (original.isAlive()) original.destroyForcibly();
            try { original.waitFor(CLEANUP_MILLIS, TimeUnit.MILLISECONDS); }
            catch (InterruptedException signal) { interrupted = true; }
        } catch (RuntimeException ignored) {
            // The caller reports the unconfirmed cleanup boundary.
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
        return false;
    }
}
