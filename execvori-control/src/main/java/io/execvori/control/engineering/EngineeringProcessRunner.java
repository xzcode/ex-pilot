package io.execvori.control.engineering;

import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.RuntimeCleanupException;
import io.execvori.runtime.spi.process.ProcessAncestry;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongConsumer;

/** Direct, single-start host process execution. A process result is returned only after owned cleanup. */
final class EngineeringProcessRunner {
    record Result(int exitCode, String output, boolean truncated, long bytes) { }

    static Result run(List<String> argv, Path workspace, Map<String, String> environment,
                      Duration timeout, int maxOutputBytes, CancellationToken cancellation, LongConsumer started) {
        check(cancellation);
        Process process;
        try {
            ProcessBuilder builder = new ProcessBuilder(argv).directory(workspace.toFile()).redirectErrorStream(true);
            builder.environment().clear(); builder.environment().putAll(environment);
            process = builder.start();
        } catch (IOException failed) {
            throw new IllegalArgumentException("The configured executable could not be started");
        }
        ProcessAncestry ancestry = null;
        Thread reader = null;
        Output output = new Output(maxOutputBytes);
        boolean interrupted = false;
        Boolean initialStop = null;
        String initialCleanup = "not reached";
        long deadline = System.nanoTime() + timeout.toNanos();
        try {
            ancestry = new ProcessAncestry(process);
            process.getOutputStream().close();
            // Source inspection can run under the controller's monitor on a virtual caller.
            // I/O helpers must not depend on an available virtual-thread carrier to finish cleanup.
            reader = Thread.ofPlatform().daemon().name("engineering-output").start(() -> output.read(process));
            started.accept(process.pid());
            while (process.isAlive()) {
                ancestry.observe(); check(cancellation);
                if (System.nanoTime() >= deadline) throw new IllegalArgumentException("The configured process exceeded its deadline");
                if (output.exceeded.get()) throw new IllegalArgumentException("The configured process exceeded its output limit");
                process.waitFor(20, TimeUnit.MILLISECONDS);
            }
            check(cancellation);
            if (System.nanoTime() >= deadline) throw new IllegalArgumentException("The configured process exceeded its deadline");
            initialStop = stop(process, ancestry);
            initialCleanup = cleanupState(process, ancestry, reader, List.of());
            if (!initialStop) throw new RuntimeCleanupException("Engineering owned-process cleanup is unconfirmed; "
                    + initialCleanup);
            reader.join(Duration.ofSeconds(1));
            if (reader.isAlive()) throw new RuntimeCleanupException("Engineering process output remained open after cleanup");
            if (output.failed.get()) throw new IllegalArgumentException("The configured process output could not be read completely");
            return new Result(process.exitValue(), output.text(), output.exceeded.get(), output.bytes);
        } catch (IOException failed) {
            throw new IllegalArgumentException("The configured process streams could not be initialized");
        } catch (InterruptedException stopped) {
            interrupted = true; throw new CancellationException("Engineering process execution was interrupted");
        } finally {
            interrupted |= Thread.interrupted();
            boolean stopped = stop(process, ancestry);
            var closers = new ArrayList<Thread>();
            closers.add(Thread.ofPlatform().daemon().name("engineering-output-close").start(() -> { try { process.getInputStream().close(); } catch (IOException ignored) { } }));
            closers.add(Thread.ofPlatform().daemon().name("engineering-input-close").start(() -> { try { process.getOutputStream().close(); } catch (IOException ignored) { } }));
            closers.add(Thread.ofPlatform().daemon().name("engineering-error-close").start(() -> { try { process.getErrorStream().close(); } catch (IOException ignored) { } }));
            if (reader != null) closers.add(reader);
            long cleanupDeadline = System.nanoTime() + Duration.ofSeconds(1).toNanos();
            for (Thread thread : closers) {
                while (thread.isAlive() && System.nanoTime() < cleanupDeadline) {
                    try { thread.join(Duration.ofNanos(Math.max(1, cleanupDeadline - System.nanoTime()))); }
                    catch (InterruptedException signal) { interrupted = true; }
                }
            }
            if (interrupted) Thread.currentThread().interrupt();
            if (!stopped || closers.stream().anyMatch(Thread::isAlive))
                throw new RuntimeCleanupException("Engineering process or stream cleanup is unconfirmed; retain the workspace guard; initialStop="
                        + initialStop + "; initialCleanup={" + initialCleanup + "}; finalStop=" + stopped + "; finalCleanup={"
                        + cleanupState(process, ancestry, reader, closers) + "}");
        }
    }

    private static boolean stop(Process process, ProcessAncestry ancestry) {
        boolean interrupted = Thread.interrupted();
        boolean failure = ancestry == null;
        long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
        try {
            if (ancestry != null) {
                try { ancestry.observe(); ancestry.destroyDescendants(false); }
                catch (RuntimeException unknown) { failure = true; }
            }
            // Give observed children a short chance to stop while their parent still establishes ownership.
            long gentle = Math.min(deadline, System.nanoTime() + Duration.ofMillis(100).toNanos());
            while (ancestry != null && !ancestry.descendantsStopped() && System.nanoTime() < gentle) {
                try { ancestry.observe(); Thread.sleep(10); }
                catch (InterruptedException signal) { interrupted = true; }
                catch (RuntimeException unknown) { failure = true; break; }
            }
            while (System.nanoTime() < deadline) {
                try {
                    if (ancestry != null) { ancestry.observe(); ancestry.destroyDescendants(true); }
                    if (process.isAlive()) process.destroyForcibly();
                    // A remembered, unproven candidate is never a kill target. Let that identified instance
                    // exit naturally within this same deadline before deciding cleanup remains uncertain.
                    if (!process.isAlive() && ancestry != null && ancestry.descendantsStopped()
                            && !ancestry.hasUnconfirmedDescendants()) break;
                    Thread.sleep(10);
                } catch (InterruptedException signal) { interrupted = true; }
                catch (RuntimeException unknown) { failure = true; break; }
            }
            return !failure && !process.isAlive() && ancestry.descendantsStopped() && !ancestry.hasUnconfirmedDescendants();
        } finally { if (interrupted) Thread.currentThread().interrupt(); }
    }

    private static void check(CancellationToken cancellation) {
        if (cancellation.isCancellationRequested() || Thread.currentThread().isInterrupted())
            throw new CancellationException("Engineering execution was canceled");
    }

    /** Only lifecycle flags and fixed helper names: no PID, argv, environment, paths or command output. */
    private static String cleanupState(Process process, ProcessAncestry ancestry, Thread reader, List<Thread> closers) {
        try {
            return "rootAlive=" + process.isAlive() + "; knownDescendantsStopped=" + (ancestry == null ? "unknown" : ancestry.descendantsStopped())
                    + "; unconfirmedDescendants=" + (ancestry == null ? "unknown" : ancestry.hasUnconfirmedDescendants())
                    + "; ancestry=" + (ancestry == null ? "unavailable" : ancestry.diagnostics())
                    + "; readerAlive=" + (reader != null && reader.isAlive())
                    + "; liveHelpers=" + closers.stream().filter(Thread::isAlive).map(Thread::getName).toList();
        } catch (RuntimeException unavailable) { return "cleanupFlags=unavailable"; }
    }

    private static final class Output {
        private final int maximum;
        private final ByteArrayOutputStream retained = new ByteArrayOutputStream();
        private final AtomicBoolean exceeded = new AtomicBoolean();
        private final AtomicBoolean failed = new AtomicBoolean();
        private long bytes;
        Output(int maximum) { this.maximum = maximum; }
        void read(Process process) {
            try (var input = process.getInputStream()) {
                byte[] buffer = new byte[4096]; int read;
                while ((read = input.read(buffer)) != -1) {
                    bytes += read;
                    int keep = Math.min(read, maximum - retained.size());
                    if (keep > 0) retained.write(buffer, 0, keep);
                    if (bytes > maximum) exceeded.set(true);
                }
            } catch (IOException failure) { failed.set(true); }
        }
        String text() { return retained.toString(StandardCharsets.UTF_8); }
    }
}
