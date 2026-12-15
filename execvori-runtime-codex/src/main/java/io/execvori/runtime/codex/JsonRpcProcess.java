package io.execvori.runtime.codex;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Bounded JSONL transport. Reader threads only enqueue; application callbacks remain on the worker. */
final class JsonRpcProcess {
    static final int MAX_LINE_BYTES = 2 * 1024 * 1024;
    static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder().streamReadConstraints(
            StreamReadConstraints.builder().maxNestingDepth(64).maxStringLength(MAX_LINE_BYTES).build()).build());
    private final OwnedProcess owned;
    private final ArrayBlockingQueue<byte[]> lines = new ArrayBlockingQueue<>(8);
    private final ArrayBlockingQueue<byte[]> outgoing = new ArrayBlockingQueue<>(8);
    private final AtomicReference<String> failure = new AtomicReference<>();
    private final Thread stdout;
    private final Thread stderr;
    private final Thread stdin;
    private volatile boolean eof;

    JsonRpcProcess(Process process) {
        owned = new OwnedProcess(process);
        stdin = Thread.ofVirtual().name("execvori-codex-stdin-" + process.pid()).start(() -> {
            try {
                for (;;) {
                    byte[] frame = outgoing.take();
                    process.getOutputStream().write(frame);
                    process.getOutputStream().write('\n');
                    process.getOutputStream().flush();
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (IOException closed) {
                failure.compareAndSet(null, "Codex input pipe closed");
            }
        });
        stdout = Thread.ofVirtual().name("execvori-codex-stdout-" + process.pid()).start(this::readStdout);
        stderr = Thread.ofVirtual().name("execvori-codex-stderr-" + process.pid()).start(() -> {
            // Do not retain, print or return provider stderr: it may contain private configuration.
            try (InputStream input = process.getErrorStream()) {
                byte[] buffer = new byte[4096];
                while (input.read(buffer) >= 0) { }
            } catch (IOException ignored) { }
        });
    }

    long pid() { return owned.process().pid(); }

    void send(ObjectNode message) {
        try {
            byte[] bytes = JSON.writeValueAsBytes(message);
            if (bytes.length > MAX_LINE_BYTES) throw new ProtocolException("Codex request exceeds the protocol frame limit");
            if (!outgoing.offer(bytes)) throw new ProtocolException("Codex input queue exceeded its bounded capacity");
        } catch (IOException failure) {
            throw new ProtocolException("Codex input pipe closed");
        }
    }

    JsonNode poll(long milliseconds) throws InterruptedException {
        owned.observeDescendants();
        String problem = failure.get();
        if (problem != null) throw new ProtocolException(problem);
        byte[] line = lines.poll(milliseconds, TimeUnit.MILLISECONDS);
        if (line != null) {
            try {
                JsonNode value = JSON.readTree(line);
                if (value == null || !value.isObject()) throw new ProtocolException("Codex sent a non-object protocol frame");
                return value;
            } catch (IOException malformed) {
                throw new ProtocolException("Codex sent malformed JSON");
            }
        }
        if (eof || !owned.process().isAlive()) throw new ProtocolException("Codex process exited before completing the protocol");
        return null;
    }

    boolean stop() {
        boolean stopped = owned.stop(Duration.ofSeconds(2));
        stdin.interrupt();
        stdout.interrupt();
        stderr.interrupt();
        boolean interrupted = Thread.interrupted();
        long deadline = System.nanoTime() + Duration.ofMillis(500).toNanos();
        for (Thread reader : new Thread[] {stdin, stdout, stderr}) {
            while (reader.isAlive() && System.nanoTime() < deadline) {
                try { reader.join(Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()))); }
                catch (InterruptedException ignored) { interrupted = true; }
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
        return stopped && !stdin.isAlive() && !stdout.isAlive() && !stderr.isAlive();
    }

    private void readStdout() {
        try (InputStream input = owned.process().getInputStream()) {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int size; (size = input.read(buffer)) >= 0;) {
                for (int i = 0; i < size; i++) {
                    int value = buffer[i] & 255;
                    if (value == '\n') {
                        if (line.size() != 0) lines.put(line.toByteArray());
                        line.reset();
                    } else {
                        if (line.size() >= MAX_LINE_BYTES) {
                            failure.compareAndSet(null, "Codex output exceeded the protocol frame limit");
                            owned.process().toHandle().destroy();
                            return;
                        }
                        line.write(value);
                    }
                }
            }
            if (line.size() > 0) failure.compareAndSet(null, "Codex ended with an incomplete protocol frame");
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } catch (IOException ignored) {
            // The consumer observes EOF; cleanup intentionally closes these streams.
        } finally {
            eof = true;
        }
    }
}
