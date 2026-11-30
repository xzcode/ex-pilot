package io.execvori.runtime.external;

import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Bounded UTF-8 NDJSON transport. Stderr is drained but never retained as task content. */
final class JsonProcess {
    static final int MAX_FRAME = 2 * 1024 * 1024;
    static final ObjectMapper JSON = JsonMapper.builder().build();
    static {
        JSON.getFactory().setStreamReadConstraints(StreamReadConstraints.builder()
                .maxNestingDepth(64).maxStringLength(MAX_FRAME).maxNumberLength(128).build());
    }
    private final OwnedProcess owned;
    private final ArrayBlockingQueue<JsonNode> messages = new ArrayBlockingQueue<>(128);
    private final AtomicReference<String> error = new AtomicReference<>();
    private volatile boolean eof;
    private final Thread reader;
    private final Thread monitor;

    JsonProcess(List<String> command, Path cwd, Map<String, String> environment) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(command).directory(cwd.toFile());
        builder.environment().putAll(environment);
        owned = new OwnedProcess(builder.start());
        reader = Thread.ofVirtual().start(this::read);
        Thread.ofVirtual().start(() -> {
            try (var input = owned.process().getErrorStream()) { input.transferTo(java.io.OutputStream.nullOutputStream()); }
            catch (IOException ignored) { }
        });
        monitor = Thread.ofVirtual().start(() -> {
            try { while (owned.process().isAlive()) { owned.observeDescendants(); Thread.sleep(25); } }
            catch (InterruptedException ignored) { }
        });
    }

    private void read() {
        try (var input = owned.process().getInputStream()) {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            byte[] bytes = new byte[8192];
            for (int count; (count = input.read(bytes)) != -1;) {
                for (int index = 0; index < count; index++) {
                    if (bytes[index] == '\n') {
                        if (line.size() > 0) {
                            JsonNode node = JSON.readTree(line.toByteArray());
                            if (node == null || !node.isObject()) throw new IOException();
                            if (!messages.offer(node, 2, TimeUnit.SECONDS)) {
                                error.compareAndSet(null, "Provider output queue overflowed"); return;
                            }
                        }
                        line.reset();
                    } else {
                        if (line.size() >= MAX_FRAME) { error.compareAndSet(null, "Provider protocol frame exceeded the limit"); return; }
                        line.write(bytes[index]);
                    }
                }
            }
            if (line.size() != 0) error.compareAndSet(null, "Provider ended with an incomplete protocol frame");
        } catch (IOException | InterruptedException malformed) {
            error.compareAndSet(null, "Provider protocol stream is malformed or closed");
        } finally { eof = true; }
    }

    JsonNode poll() throws InterruptedException {
        String failed = error.get();
        if (failed != null) throw new ProviderException(failed);
        JsonNode message = messages.poll(50, TimeUnit.MILLISECONDS);
        if (message == null && eof) throw new ProviderException("Provider process ended before a matched result");
        return message;
    }

    synchronized void write(JsonNode message) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(message);
        if (bytes.length > MAX_FRAME) throw new ProviderException("Provider request exceeded the frame limit");
        owned.process().getOutputStream().write(bytes);
        owned.process().getOutputStream().write('\n');
        owned.process().getOutputStream().flush();
    }

    long pid() { return owned.process().pid(); }
    boolean stop() {
        boolean stopped = owned.stop(Duration.ofSeconds(3));
        reader.interrupt(); monitor.interrupt();
        return stopped;
    }
}
