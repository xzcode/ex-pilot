package io.execvori.runtime.nativeapi;

import io.execvori.runtime.spi.process.ProcessAncestry;
import java.io.IOException;
import java.time.Duration;

/** Tracks only the process we launched and descendants observed while their ancestry was known. */
final class NativeOwnedProcess {
    private final Process process;
    private final ProcessAncestry ancestry;
    private boolean stopped;

    NativeOwnedProcess(Process process) { this.process = process; ancestry = new ProcessAncestry(process); }
    Process process() { return process; }

    void observe() {
        ancestry.observe();
    }

    synchronized boolean stop(Duration timeout) {
        if (stopped) return true;
        boolean interrupted = Thread.interrupted();
        long deadline = System.nanoTime() + timeout.toNanos();
        try {
            observe();
            Thread.ofVirtual().start(() -> { try { process.getOutputStream().close(); } catch (IOException ignored) { } });
            ancestry.destroyDescendants(false);
            long gentle = Math.min(deadline, System.nanoTime() + Duration.ofMillis(250).toNanos());
            while (alive() && System.nanoTime() < gentle) {
                observe();
                try { Thread.sleep(10); } catch (InterruptedException ignored) { interrupted = true; }
            }
            if (process.isAlive()) process.destroy();
            while (alive() && System.nanoTime() < deadline) {
                observe();
                ancestry.destroyDescendants(true);
                if (process.isAlive()) process.destroyForcibly();
                try { Thread.sleep(10); } catch (InterruptedException ignored) { interrupted = true; }
            }
            stopped = !alive() && !ancestry.hasUnconfirmedDescendants();
            return stopped;
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private boolean alive() {
        return process.isAlive() || !ancestry.descendantsStopped();
    }
}
