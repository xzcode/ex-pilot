package io.execvori.runtime.external;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Owns the launched process and observed descendants; no shell, global process search or PID-only kill. */
final class OwnedProcess {
    private final Process process;
    private final Map<Long, ProcessHandle> descendants = new ConcurrentHashMap<>();
    private final Object stopLock = new Object();
    private volatile boolean stopped;

    OwnedProcess(Process process) { this.process = process; }

    Process process() { return process; }

    void observeDescendants() {
        if (process.isAlive()) {
            process.descendants().forEach(handle -> descendants.putIfAbsent(handle.pid(), handle));
        }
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
                descendants.values().forEach(ProcessHandle::destroy);
                long graceful = Math.min(deadline, System.nanoTime() + Duration.ofMillis(300).toNanos());
                while (alive() && System.nanoTime() < graceful) {
                    observeDescendants();
                    try { Thread.sleep(10); } catch (InterruptedException ignored) { interrupted = true; }
                }
                process.toHandle().destroy();
                while (alive() && System.nanoTime() < deadline) {
                    observeDescendants();
                    descendants.values().forEach(handle -> { if (handle.isAlive()) handle.destroyForcibly(); });
                    if (process.isAlive()) process.toHandle().destroyForcibly();
                    try { Thread.sleep(10); } catch (InterruptedException ignored) { interrupted = true; }
                }
                stopped = !alive();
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
        return process.isAlive() || descendants.values().stream().anyMatch(ProcessHandle::isAlive);
    }
}
