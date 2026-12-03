package io.execvori.runtime.nativeapi;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.RuntimeCleanupException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * A single owned stdio server speaking the pinned MCP 2025-11-25 tools subset. The caller must
 * obtain launch approval before open, and a separate approval before every call. This is a
 * trusted host process, not a sandbox. No remote transport, root, sampling or elicitation exists.
 */
public final class McpClient implements AutoCloseable {
    public static final String PROTOCOL_VERSION = "2025-11-25";
    private static final Duration CLEANUP_TIMEOUT = Duration.ofSeconds(3);
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(40)
                    .maxStringLength(1_048_576).maxNumberLength(64).build()).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private final String serverId;
    private final McpOptions.Server configuration;
    private final McpOptions options;
    private final String executableSha256;
    private final CancellationToken lifetimeCancellation;
    private final Process process;
    private final NativeOwnedProcess owned;
    private final ArrayBlockingQueue<JsonNode> incoming = new ArrayBlockingQueue<>(32);
    private final AtomicReference<String> failure = new AtomicReference<>();
    private final AtomicBoolean changed = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean busy = new AtomicBoolean();
    private final Object outputGate = new Object();
    private final Object writerRegistrationGate = new Object();
    private final Thread reader;
    private final Thread stderr;
    private final Thread watcher;
    private final Set<String> serverRequestIds = new HashSet<>();
    private final Set<Thread> writers = ConcurrentHashMap.newKeySet();
    private volatile String pendingId;
    private long sequence;
    private List<Tool> tools = List.of();
    private Map<String, Tool> byModelName = Map.of();
    private String manifest;

    public record Tool(String serverId, String name, String modelName, String description,
                       JsonNode inputSchema, JsonNode outputSchema, String sha256) {
        public Tool {
            if (!McpClient.modelName(serverId, name).equals(modelName) || description == null || description.length() > 4096
                    || sha256 == null || !sha256.matches("[a-f0-9]{64}")) throw invalid("Invalid frozen MCP tool metadata");
            McpSchema.validUnicode(description);
            McpSchema.validateSchema(inputSchema);
            if (outputSchema != null) McpSchema.validateSchema(outputSchema);
            inputSchema = inputSchema.deepCopy();
            outputSchema = outputSchema == null ? null : outputSchema.deepCopy();
        }
        @Override public JsonNode inputSchema() { return inputSchema.deepCopy(); }
        @Override public JsonNode outputSchema() { return outputSchema == null ? null : outputSchema.deepCopy(); }
        public NativeModel.ToolDefinition definition() {
            return new NativeModel.ToolDefinition(modelName, "Untrusted local MCP tool " + serverId + "/" + name
                    + ". A separate user approval is required for every call. " + description, inputSchema);
        }
    }

    /** A stable collision-checked namespace, independent of discovery ordering. */
    public static String modelName(String serverId, String originalToolName) {
        if (serverId == null || !serverId.matches("[a-z][a-z0-9_-]{0,19}")
                || originalToolName == null || !originalToolName.matches("[A-Za-z0-9_.-]{1,128}"))
            throw invalid("Invalid MCP server or tool identifier");
        return "mcp_" + serverId + "_" + sha256(originalToolName.getBytes(StandardCharsets.UTF_8)).substring(0, 24);
    }

    /** Inspect this value before presenting launch approval; values from the environment are excluded. */
    public static String executableSha256(McpOptions.Server server) {
        return executable(server).sha256();
    }

    public static McpClient open(String serverId, McpOptions.Server server, Path workspace, McpOptions options,
                                 String expectedExecutableSha256, CancellationToken cancellation,
                                 Consumer<EventPayload> observer) {
        Objects.requireNonNull(cancellation, "cancellation");
        Objects.requireNonNull(observer, "observer");
        Objects.requireNonNull(server, "server");
        Objects.requireNonNull(options, "options");
        if (serverId == null || !serverId.matches("[a-z][a-z0-9_-]{0,19}")) throw invalid("Invalid MCP server identifier");
        if (expectedExecutableSha256 == null || !expectedExecutableSha256.matches("[a-f0-9]{64}"))
            throw invalid("MCP startup requires the reviewed executable digest");
        checkCancellation(cancellation);
        Executable executable = executable(server);
        if (!expectedExecutableSha256.equals(executable.sha256())) throw invalid("The MCP executable changed after review");
        Map<String, String> environment = new LinkedHashMap<>();
        environment.put("LANG", "C.UTF-8"); environment.put("LC_ALL", "C.UTF-8");
        String windowsRoot = System.getenv("SystemRoot");
        if (System.getProperty("os.name").startsWith("Windows")) {
            if (windowsRoot == null || windowsRoot.isBlank()) throw invalid("The Windows system environment is unavailable");
            environment.put("SystemRoot", windowsRoot);
            environment.put("PATH", Path.of(windowsRoot, "System32").toString());
        } else environment.put("PATH", "/usr/bin:/bin");
        for (String name : server.environment()) {
            String value = System.getenv(name);
            if (value == null || value.length() > 32_768 || value.indexOf('\0') >= 0)
                throw invalid("An explicitly configured MCP environment variable is absent or invalid");
            environment.put(name, value);
        }
        McpClient client;
        try {
            Path directory = workspace.toRealPath();
            if (directory.getParent() == null || !Files.isDirectory(directory)) throw invalid("MCP requires an existing non-root workspace");
            List<String> argv = new ArrayList<>(server.argv()); argv.set(0, executable.path().toString());
            ProcessBuilder builder = new ProcessBuilder(argv).directory(directory.toFile());
            builder.environment().clear(); builder.environment().putAll(environment);
            checkCancellation(cancellation);
            client = new McpClient(serverId, server, options, executable.sha256(), cancellation, builder.start());
        } catch (IOException unavailable) { throw invalid("The reviewed MCP program could not be started"); }
        try {
            observer.accept(new EventPayload.RuntimeStarted("mcp-stdio-" + PROTOCOL_VERSION,
                    client.process.pid(), "mcp:" + serverId, "local-mcp:" + serverId));
            client.initialize(cancellation);
            return client;
        } catch (RuntimeException | Error unsuccessful) {
            client.close(); throw unsuccessful;
        }
    }

    private McpClient(String serverId, McpOptions.Server configuration, McpOptions options, String executableSha256,
                      CancellationToken lifetimeCancellation, Process process) {
        this.serverId = serverId; this.configuration = configuration; this.options = options; this.process = process;
        this.executableSha256 = executableSha256;
        this.lifetimeCancellation = lifetimeCancellation;
        owned = new NativeOwnedProcess(process);
        reader = Thread.ofVirtual().name("mcp-stdout-" + serverId).start(this::readMessages);
        stderr = Thread.ofVirtual().name("mcp-stderr-" + serverId).start(this::discardStderr);
        watcher = Thread.ofVirtual().name("mcp-process-" + serverId).start(() -> {
            while (!closed.get()) {
                owned.observe();
                try { Thread.sleep(20); } catch (InterruptedException stopped) { return; }
            }
        });
    }

    public List<Tool> tools() { return tools; }
    public String manifest() { return manifest; }
    public String manifestSha256() { return sha256(manifest.getBytes(StandardCharsets.UTF_8)); }

    /** Call at every subsequent model/tool boundary; a changed catalog is never silently refreshed. */
    public void assertCatalogCurrent() { assertCatalogCurrent(lifetimeCancellation); }

    public void assertCatalogCurrent(CancellationToken cancellation) {
        checkCancellation(cancellation);
        checkHealthy();
        if (changed.get()) throw invalid("The MCP tool catalog changed; start a separately reviewed run");
        if (pendingId == null) {
            JsonNode queued; int count = 0;
            long deadline = System.nanoTime() + options.requestTimeout().toNanos();
            while ((queued = incoming.poll()) != null) {
                if (++count > 128 || System.nanoTime() >= deadline) throw invalid("MCP idle request budget exceeded");
                if (!queued.has("method")) throw invalid("MCP server emitted an unsolicited or duplicate response");
                handleServerMessage(queued, deadline, cancellation);
            }
        }
    }

    public void validate(Tool tool, JsonNode arguments) {
        Objects.requireNonNull(tool, "tool");
        Tool admitted = byModelName.get(tool.modelName());
        if (admitted == null || !admitted.equals(tool)) throw invalid("MCP tool is outside the frozen allowed catalog");
        if (encoded(arguments).length > options.maxMessageBytes() / 2) throw invalid("MCP arguments exceed the request budget");
        McpSchema.validateArguments(admitted.inputSchema(), arguments);
    }

    /** The caller records its durable operation intent and obtains a one-time approval first. */
    public NativeTools.ToolResult call(Tool tool, JsonNode arguments, CancellationToken cancellation) {
        if (!busy.compareAndSet(false, true)) throw invalid("Only one MCP call may own a server at a time");
        try {
            assertCatalogCurrent(cancellation); validate(tool, arguments); checkCancellation(cancellation);
            ObjectNode params = JSON.createObjectNode().put("name", tool.name()); params.set("arguments", arguments.deepCopy());
            JsonNode result = exchange("tools/call", params, cancellation);
            // Even a completed response is not accepted after a concurrent capability mutation.
            assertCatalogCurrent(cancellation);
            if (!result.isObject() || !result.path("content").isArray() || result.path("content").size() > 128
                    || result.has("isError") && !result.get("isError").isBoolean()) throw invalid("Invalid MCP tool result");
            StringBuilder text = new StringBuilder();
            for (JsonNode block : result.path("content")) {
                if (!block.isObject() || !"text".equals(block.path("type").asText()) || !block.path("text").isTextual())
                    throw invalid("This MCP profile accepts text and structured JSON results only");
                if (!text.isEmpty()) text.append('\n');
                text.append(block.get("text").textValue());
                if (text.length() > options.maxOutputChars()) throw invalid("MCP tool output exceeds the retention budget");
            }
            JsonNode structured = result.get("structuredContent");
            boolean error = result.path("isError").asBoolean(false);
            if (structured != null) {
                if (!structured.isObject()) throw invalid("MCP structured content requires an object");
                if (tool.outputSchema() != null) McpSchema.validateArguments(tool.outputSchema(), structured);
                if (!text.isEmpty()) text.append('\n');
                text.append("Structured JSON: ").append(canonical(structured));
            } else if (tool.outputSchema() != null && !error) throw invalid("MCP result omitted its required structured output");
            if (text.length() > options.maxOutputChars()) throw invalid("MCP tool output exceeds the retention budget");
            checkCancellation(cancellation); assertCatalogCurrent(cancellation);
            return new NativeTools.ToolResult(text.toString(), error, null, false);
        } finally { busy.set(false); }
    }

    private void initialize(CancellationToken cancellation) {
        ObjectNode params = JSON.createObjectNode().put("protocolVersion", PROTOCOL_VERSION);
        params.set("capabilities", JSON.createObjectNode());
        params.set("clientInfo", JSON.createObjectNode().put("name", "Execvori EX").put("version", NativeRuntime.VERSION));
        JsonNode result = exchange("initialize", params, cancellation);
        if (!PROTOCOL_VERSION.equals(result.path("protocolVersion").asText())
                || !result.path("capabilities").isObject() || !result.path("capabilities").path("tools").isObject()
                || !result.path("serverInfo").isObject()) throw invalid("MCP server did not negotiate the pinned tools profile");
        String serverName = boundedText(result.path("serverInfo"), "name", 128, true);
        String version = boundedText(result.path("serverInfo"), "version", 128, true);
        JsonNode listChanged = result.path("capabilities").path("tools").get("listChanged");
        if (listChanged != null && !listChanged.isBoolean()) throw invalid("Invalid MCP tools capability");
        // Server-supplied instructions are deliberately not adopted as execution instructions.
        send(JSON.createObjectNode().put("jsonrpc", "2.0").put("method", "notifications/initialized"),
                System.nanoTime() + options.requestTimeout().toNanos(), cancellation);
        TreeMap<String, Tool> found = new TreeMap<>();
        Set<String> allNames = new HashSet<>(), cursors = new HashSet<>();
        String cursor = null;
        for (int page = 0; ; page++) {
            if (page >= options.maxPages()) throw invalid("MCP tool discovery exceeded its page budget");
            ObjectNode arguments = JSON.createObjectNode(); if (cursor != null) arguments.put("cursor", cursor);
            JsonNode listing = exchange("tools/list", arguments, cancellation);
            assertCatalogCurrent(cancellation);
            if (!listing.isObject() || !listing.path("tools").isArray()) throw invalid("Invalid MCP tool list");
            for (JsonNode descriptor : listing.path("tools")) {
                String name = boundedText(descriptor, "name", 128, true);
                if (!name.matches("[A-Za-z0-9_.-]{1,128}") || !allNames.add(name) || allNames.size() > options.maxTools())
                    throw invalid("MCP discovery contained duplicate names or exceeded its tool budget");
                if (!configuration.allowedTools().contains(name)) continue;
                String description = boundedText(descriptor, "description", 4096, false);
                JsonNode execution = descriptor.get("execution");
                if (execution != null && (!execution.isObject() || execution.has("taskSupport")
                        && !Set.of("forbidden", "optional").contains(execution.get("taskSupport").asText())))
                    throw invalid("Task-required MCP tools are not supported");
                Tool tool = new Tool(serverId, name, modelName(serverId, name), description,
                        descriptor.get("inputSchema"), descriptor.get("outputSchema"), sha256(encoded(canonicalNode(descriptor))));
                if (found.put(tool.modelName(), tool) != null) throw invalid("MCP tool namespace collision");
            }
            JsonNode next = listing.get("nextCursor");
            if (next == null) break;
            if (!next.isTextual() || next.textValue().isEmpty() || next.textValue().length() > 1024 || !cursors.add(next.textValue()))
                throw invalid("Invalid or repeated MCP pagination cursor");
            cursor = next.textValue();
        }
        Set<String> admittedNames = new HashSet<>(); found.values().forEach(tool -> admittedNames.add(tool.name()));
        if (!admittedNames.equals(configuration.allowedTools())) throw invalid("An explicitly allowed MCP tool is missing from discovery");
        tools = List.copyOf(found.values()); byModelName = Map.copyOf(found);
        ObjectNode frozen = JSON.createObjectNode().put("protocolVersion", PROTOCOL_VERSION).put("serverId", serverId)
                .put("serverName", serverName).put("serverVersion", version).put("executableSha256", executableSha256);
        ArrayNode definitions = frozen.putArray("tools");
        for (Tool tool : tools) {
            ObjectNode entry = definitions.addObject().put("name", tool.name()).put("modelName", tool.modelName())
                    .put("description", tool.description()).put("sha256", tool.sha256());
            entry.set("inputSchema", tool.inputSchema());
            if (tool.outputSchema() != null) entry.set("outputSchema", tool.outputSchema());
        }
        manifest = canonical(frozen); assertCatalogCurrent(cancellation);
    }

    private JsonNode exchange(String method, JsonNode params, CancellationToken cancellation) {
        assertCatalogCurrent(cancellation); checkCancellation(cancellation);
        String id = "mcp-" + ++sequence;
        long deadline = System.nanoTime() + options.requestTimeout().toNanos();
        pendingId = id;
        try {
            ObjectNode request = JSON.createObjectNode().put("jsonrpc", "2.0").put("id", id).put("method", method);
            request.set("params", params); send(request, deadline, cancellation);
            int ancillary = 0;
            while (true) {
                checkCancellation(cancellation); checkHealthy();
                if (System.nanoTime() >= deadline) throw invalid("MCP request timed out; its outcome is not replayable");
                JsonNode message;
                try { message = incoming.poll(20, TimeUnit.MILLISECONDS); }
                catch (InterruptedException stopped) { Thread.currentThread().interrupt(); throw new CancellationException("MCP request interrupted"); }
                if (message == null) continue;
                if (message.has("method")) {
                    if (++ancillary > 128) throw invalid("MCP ancillary message budget exceeded");
                    handleServerMessage(message, deadline, cancellation); continue;
                }
                if (!message.path("id").isTextual() || !id.equals(message.path("id").textValue()))
                    throw invalid("MCP response correlation failed");
                if (message.has("error")) {
                    JsonNode error = message.get("error");
                    if (!error.isObject() || !error.path("code").isIntegralNumber() || !error.path("message").isTextual())
                        throw invalid("Malformed MCP protocol error");
                    throw invalid("MCP server returned a protocol error; no automatic retry was attempted");
                }
                if (!message.path("result").isObject()) throw invalid("MCP result requires an object");
                return message.get("result");
            }
        } catch (NativeTools.ToolException invalid) {
            failure.compareAndSet(null, invalid.getMessage()); throw invalid;
        } finally { pendingId = null; }
    }

    private void handleServerMessage(JsonNode message, long deadline, CancellationToken cancellation) {
        String method = message.path("method").textValue();
        if (!message.has("id")) return; // Allowed notifications were classified by the reader.
        JsonNode id = message.get("id");
        if (!(id.isTextual() && id.textValue().length() <= 128 || id.isIntegralNumber() && id.canConvertToLong())
                || !serverRequestIds.add(canonical(id)) || serverRequestIds.size() > 128)
            throw invalid("MCP server request identities are invalid or repeated");
        ObjectNode reply = JSON.createObjectNode().put("jsonrpc", "2.0"); reply.set("id", id);
        if ("ping".equals(method)) reply.set("result", JSON.createObjectNode());
        else reply.set("error", JSON.createObjectNode().put("code", -32601)
                .put("message", "Execvori does not expose this client capability"));
        send(reply, deadline, cancellation);
    }

    private void send(JsonNode message, long deadline, CancellationToken cancellation) {
        byte[] bytes = encoded(message);
        if (bytes.length > options.maxMessageBytes()) throw invalid("MCP request exceeded its message budget");
        CompletableFuture<Void> written = new CompletableFuture<>();
        Thread writer = Thread.ofVirtual().name("mcp-stdin-" + serverId).unstarted(() -> {
            try {
                synchronized (outputGate) { process.getOutputStream().write(bytes); process.getOutputStream().write('\n'); process.getOutputStream().flush(); }
                written.complete(null);
            } catch (IOException | RuntimeException unavailable) { written.completeExceptionally(unavailable); }
            finally { writers.remove(Thread.currentThread()); }
        });
        synchronized (writerRegistrationGate) {
            if (closed.get()) throw invalid("MCP session is closed");
            if (writers.size() >= 4) throw invalid("MCP writer ownership budget exceeded");
            writers.add(writer); writer.start();
        }
        while (true) {
            checkCancellation(cancellation); checkHealthy();
            if (System.nanoTime() >= deadline) throw invalid("MCP request write timed out; no retry was attempted");
            try { written.get(20, TimeUnit.MILLISECONDS); return; }
            catch (TimeoutException waiting) { /* Observe cancellation and the same fixed deadline. */ }
            catch (ExecutionException unavailable) { throw invalid("MCP input pipe is unavailable"); }
            catch (InterruptedException stopped) { Thread.currentThread().interrupt(); throw new CancellationException("MCP write interrupted"); }
        }
    }

    private void readMessages() {
        try (InputStream input = process.getInputStream()) {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096]; int count; int messages = 0;
            while (!closed.get() && (count = input.read(buffer)) != -1) {
                for (int i = 0; i < count; i++) {
                    if (buffer[i] == '\n') {
                        if (++messages > 4096 || line.size() == 0) throw invalid("Invalid MCP message framing or lifetime budget");
                        byte[] bytes = line.toByteArray(); line.reset();
                        String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
                        JsonNode message = JSON.readTree(text); validateEnvelope(message);
                        if (message.has("method") && !message.has("id")) {
                            String method = message.get("method").textValue();
                            if ("notifications/tools/list_changed".equals(method)) changed.set(true);
                            else if (!Set.of("notifications/message", "notifications/progress").contains(method))
                                throw invalid("MCP server emitted an unsupported notification");
                            continue;
                        }
                        if (!message.has("method") && pendingId == null) throw invalid("MCP server emitted an unsolicited response");
                        if (!incoming.offer(message)) throw invalid("MCP inbound message queue exceeded its budget");
                    } else {
                        if (line.size() >= options.maxMessageBytes()) throw invalid("MCP message exceeded its byte budget");
                        line.write(buffer[i]);
                    }
                }
            }
            if (!closed.get()) failure.compareAndSet(null, "MCP output ended before the owned session closed");
        } catch (IOException | RuntimeException malformed) {
            if (!closed.get()) failure.compareAndSet(null, "MCP output violated the bounded protocol");
        }
    }

    private void validateEnvelope(JsonNode message) {
        if (message == null || !message.isObject() || !"2.0".equals(message.path("jsonrpc").asText()))
            throw invalid("MCP messages require JSON-RPC 2.0 objects");
        McpSchema.validateValue(message, 0, new int[]{0});
        Set<String> fields = message.has("method") ? Set.of("jsonrpc", "id", "method", "params") : Set.of("jsonrpc", "id", "result", "error");
        message.fieldNames().forEachRemaining(name -> { if (!fields.contains(name)) throw invalid("Invalid MCP message envelope"); });
        if (message.has("method")) {
            if (!message.get("method").isTextual() || message.get("method").textValue().isBlank()
                    || message.get("method").textValue().length() > 128
                    || message.has("params") && !message.get("params").isObject()) throw invalid("Invalid MCP method message");
        } else if (!message.has("id") || message.has("result") == message.has("error")) throw invalid("Invalid MCP response envelope");
    }

    private void discardStderr() {
        // Stderr can contain credentials, paths or provider diagnostics. Never retain or publish it.
        try (InputStream input = process.getErrorStream()) {
            byte[] bytes = new byte[4096]; int count; long total = 0;
            while (!closed.get() && (count = input.read(bytes)) != -1) {
                total += count;
                if (total > 4_194_304) { failure.compareAndSet(null, "MCP stderr exceeded its discard budget"); return; }
            }
        } catch (IOException unavailable) { if (!closed.get()) failure.compareAndSet(null, "MCP stderr pipe could not be drained"); }
    }

    private void checkHealthy() {
        if (closed.get()) throw invalid("MCP session is closed");
        String error = failure.get(); if (error != null) throw invalid(error);
        if (!process.isAlive()) throw invalid("MCP server process exited unexpectedly");
    }

    @Override public void close() {
        synchronized (writerRegistrationGate) { if (!closed.compareAndSet(false, true)) return; }
        boolean stopped = owned.stop(CLEANUP_TIMEOUT);
        watcher.interrupt();
        Thread pipeCloser = Thread.ofVirtual().start(() -> {
            try { process.getOutputStream().close(); } catch (IOException ignored) { }
            try { process.getInputStream().close(); } catch (IOException ignored) { }
            try { process.getErrorStream().close(); } catch (IOException ignored) { }
        });
        boolean interrupted = Thread.interrupted();
        long deadline = System.nanoTime() + Duration.ofSeconds(1).toNanos();
        List<Thread> threads = new ArrayList<>(List.of(reader, stderr, watcher, pipeCloser)); threads.addAll(writers);
        for (Thread thread : threads) {
            while (thread.isAlive() && System.nanoTime() < deadline) {
                try { thread.join(Duration.ofNanos(Math.max(1, deadline - System.nanoTime()))); }
                catch (InterruptedException ignored) { interrupted = true; }
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
        if (!stopped || threads.stream().anyMatch(Thread::isAlive) || writers.stream().anyMatch(Thread::isAlive))
            throw new RuntimeCleanupException("MCP process or pipe cleanup could not be confirmed; retain the workspace guard");
    }

    private record Executable(Path path, String sha256) { }
    private static Executable executable(McpOptions.Server server) {
        Objects.requireNonNull(server, "server");
        try {
            Path path = Path.of(server.argv().getFirst()).toRealPath();
            BasicFileAttributes before = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!before.isRegularFile() || !Files.isExecutable(path) || before.size() > 268_435_456)
                throw invalid("MCP executable is not a bounded executable regular file");
            MessageDigest digest = digest();
            try (InputStream input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                byte[] buffer = new byte[16384]; int count; long total = 0;
                while ((count = input.read(buffer)) != -1) {
                    total += count; if (total > 268_435_456) throw invalid("MCP executable changed while inspected");
                    digest.update(buffer, 0, count);
                }
            }
            BasicFileAttributes after = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!Objects.equals(before.fileKey(), after.fileKey()) || before.size() != after.size()
                    || !before.lastModifiedTime().equals(after.lastModifiedTime())) throw invalid("MCP executable changed while inspected");
            return new Executable(path, HexFormat.of().formatHex(digest.digest()));
        } catch (IOException unavailable) { throw invalid("MCP executable identity could not be inspected"); }
    }

    private static String boundedText(JsonNode node, String field, int maximum, boolean required) {
        if (node == null || !node.isObject()) throw invalid("Invalid MCP metadata");
        JsonNode value = node.get(field);
        if (value == null && !required) return "";
        if (value == null || !value.isTextual() || value.textValue().length() > maximum || required && value.textValue().isBlank())
            throw invalid("Invalid bounded MCP metadata string");
        return value.textValue();
    }

    private static JsonNode canonicalNode(JsonNode value) {
        if (value.isObject()) {
            ObjectNode result = JSON.createObjectNode(); TreeMap<String, JsonNode> fields = new TreeMap<>();
            value.fields().forEachRemaining(entry -> fields.put(entry.getKey(), entry.getValue()));
            fields.forEach((key, child) -> result.set(key, canonicalNode(child))); return result;
        }
        if (value.isArray()) { ArrayNode result = JSON.createArrayNode(); value.forEach(child -> result.add(canonicalNode(child))); return result; }
        return value.deepCopy();
    }
    private static String canonical(JsonNode value) { return new String(encoded(canonicalNode(value)), StandardCharsets.UTF_8); }
    private static byte[] encoded(JsonNode value) {
        try { return JSON.writeValueAsBytes(value); }
        catch (IOException invalid) { throw invalid("MCP JSON could not be encoded"); }
    }
    private static String sha256(byte[] bytes) { return HexFormat.of().formatHex(digest().digest(bytes)); }
    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static void checkCancellation(CancellationToken token) {
        if (token.isCancellationRequested() || Thread.currentThread().isInterrupted()) throw new CancellationException("MCP operation canceled");
    }
    private static NativeTools.ToolException invalid(String message) { return new NativeTools.ToolException(message); }
}
