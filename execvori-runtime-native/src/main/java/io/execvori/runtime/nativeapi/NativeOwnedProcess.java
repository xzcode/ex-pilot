package io.execvori.runtime.nativeapi;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Tracks only the process we launched and descendants observed while their ancestry was known. */
final class NativeOwnedProcess {
    private final Process process;
    private final Map<Long, ProcessHandle> descendants = new ConcurrentHashMap<>();
    private boolean stopped;

    NativeOwnedProcess(Process process) { this.process = process; }
    Process process() { return process; }

    void observe() {
        if (process.isAlive()) process.descendants().forEach(handle -> descendants.putIfAbsent(handle.pid(), handle));
        // A parent can exit before a previously observed child starts its own child.
        descendants.values().stream().filter(ProcessHandle::isAlive).forEach(parent ->
                parent.descendants().forEach(handle -> descendants.putIfAbsent(handle.pid(), handle)));
    }

    synchronized boolean stop(Duration timeout) {
        if (stopped) return true;
        boolean interrupted = Thread.interrupted();
        long deadline = System.nanoTime() + timeout.toNanos();
        try {
            observe();
            Thread.ofVirtual().start(() -> { try { process.getOutputStream().close(); } catch (IOException ignored) { } });
            descendants.values().forEach(handle -> { if (handle.isAlive()) handle.destroy(); });
            long gentle = Math.min(deadline, System.nanoTime() + Duration.ofMillis(250).toNanos());
            while (alive() && System.nanoTime() < gentle) {
                observe();
                try { Thread.sleep(10); } catch (InterruptedException ignored) { interrupted = true; }
            }
            if (process.isAlive()) process.destroy();
            while (alive() && System.nanoTime() < deadline) {
                observe();
                descendants.values().forEach(handle -> { if (handle.isAlive()) handle.destroyForcibly(); });
                if (process.isAlive()) process.destroyForcibly();
                try { Thread.sleep(10); } catch (InterruptedException ignored) { interrupted = true; }
            }
            stopped = !alive();
            return stopped;
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private boolean alive() {
        return process.isAlive() || descendants.values().stream().anyMatch(ProcessHandle::isAlive);
    }
}
