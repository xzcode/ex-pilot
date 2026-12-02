package io.execvori.runtime.external;

import io.execvori.runtime.spi.process.ProcessAncestry;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

/** Owns the launched process and observed descendants; no shell, global process search or PID-only kill. */
final class OwnedProcess {
    private final Process process;
    private final ProcessAncestry ancestry;
    private final Object stopLock = new Object();
    private volatile boolean stopped;

    OwnedProcess(Process process) { this.process = process; ancestry = new ProcessAncestry(process); }

    Process process() { return process; }

    void observeDescendants() {
        ancestry.observe();
    }

    boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        do {
            observeDescendants();
            if (!process.isAlive()) return true;
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) return false;
            if (process.waitFor(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(25)), TimeUnit.NANOSECONDS)) return true;
        } while (true);
    }

    boolean stop(Duration timeout) {
        synchronized (stopLock) {
            if (stopped) return true;
            boolean interrupted = Thread.interrupted();
            long deadline = System.nanoTime() + timeout.toNanos();
            try {
                observeDescendants();
                // Closing a pipe can wait behind a blocked writer. Do not hold the cleanup deadline hostage to it.
                Thread.ofVirtual().start(() -> { try { process.getOutputStream().close(); } catch (IOException ignored) { } });
                ancestry.destroyDescendants(false);
                long graceful = Math.min(deadline, System.nanoTime() + Duration.ofMillis(300).toNanos());
                while (alive() && System.nanoTime() < graceful) {
                    observeDescendants();
                    try { Thread.sleep(10); } catch (InterruptedException ignored) { interrupted = true; }
                }
                process.destroy();
                while (alive() && System.nanoTime() < deadline) {
                    observeDescendants();
                    ancestry.destroyDescendants(true);
                    if (process.isAlive()) process.destroyForcibly();
                    try { Thread.sleep(10); } catch (InterruptedException ignored) { interrupted = true; }
                }
                stopped = !alive() && !ancestry.hasUnconfirmedDescendants();
                Thread.ofVirtual().start(() -> {
                    try { process.getInputStream().close(); } catch (IOException ignored) { }
                    try { process.getErrorStream().close(); } catch (IOException ignored) { }
                });
                return stopped;
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }

    private boolean alive() {
        return process.isAlive() || !ancestry.descendantsStopped();
    }
}
