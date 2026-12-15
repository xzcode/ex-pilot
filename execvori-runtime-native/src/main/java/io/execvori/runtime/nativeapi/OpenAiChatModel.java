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
import io.execvori.runtime.spi.RuntimeCleanupException;
import io.execvori.runtime.spi.RunImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Bounded, single-choice Chat Completions SSE transport. No automatic retry, redirect, model
 * fallback or provider-side tool is enabled. The key is read from the configured environment
 * for each exchange and is never retained in model options or diagnostics.
 */
public final class OpenAiChatModel implements NativeModel {
    private static final int MAX_EVENT_BYTES = 512 * 1024;
    private static final int MAX_ARGUMENT_CHARS = 256 * 1024;
    private static final int MAX_CALLS = 32;
    // A catalog is not a response batch: NativeToolset can expose 64 MCP tools plus five local tools.
    private static final int MAX_TOOL_DEFINITIONS = 128;
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(32)
                    .maxStringLength(MAX_EVENT_BYTES).maxNumberLength(32).build()).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final NativeOptions options;
    private final Supplier<String> apiKeys;
    private final HttpClient client;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicReference<Exchange> active = new AtomicReference<>();

    public OpenAiChatModel(NativeOptions options) {
        this(options, () -> options.apiKeyEnvironment().isEmpty() ? null : System.getenv(options.apiKeyEnvironment()));
    }

    /** The local operator's credential resolver is evaluated only for this configured destination. */
    public OpenAiChatModel(NativeOptions options, Supplier<String> apiKeys) {
        this.options = Objects.requireNonNull(options, "options");
        this.apiKeys = Objects.requireNonNull(apiKeys, "apiKeys");
        client = HttpClient.newBuilder().connectTimeout(options.requestTimeout())
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Override
    public Turn stream(List<Message> messages, List<ToolDefinition> tools, int maxCompletionTokens,
                       Consumer<String> textDelta, CancellationToken cancellation) {
        return streamWithImages(messages, List.of(), tools, maxCompletionTokens, textDelta, cancellation);
    }

    @Override
    public Turn streamWithImages(List<Message> messages, List<RunImage> images, List<ToolDefinition> tools, int maxCompletionTokens,
                                 Consumer<String> textDelta, CancellationToken cancellation) {
        var reviewed = RunImage.reviewedList(images);
        Objects.requireNonNull(textDelta, "textDelta");
        Objects.requireNonNull(cancellation, "cancellation");
        if (closed.get()) throw new IllegalStateException("Native model is closed");
        if (maxCompletionTokens < 1 || maxCompletionTokens > options.maxCompletionTokens()) {
            throw new IllegalArgumentException("Invalid native model completion budget");
        }
        Exchange exchange = new Exchange(cancellation);
        if (!active.compareAndSet(null, exchange)) throw new IllegalStateException("Native model already has an active turn");
        Thread watchdog = null;
        try {
            exchange.check();
            byte[] body = request(options, messages, reviewed, tools, maxCompletionTokens, true);
            HttpRequest.Builder builder = HttpRequest.newBuilder(options.endpoint())
                    .timeout(options.requestTimeout()).header("Content-Type", "application/json")
                    .header("Accept", "text/event-stream").POST(HttpRequest.BodyPublishers.ofByteArray(body));
            String environment = options.apiKeyEnvironment();
            if (environment != null && !environment.isBlank()) {
                String key = apiKeys.get();
                if (key == null || key.isBlank() || key.length() > 8192
                        || key.chars().anyMatch(c -> c < 33 || c > 126)) {
                    throw failure("Native model API key is unavailable or invalid");
                }
                builder.header("Authorization", "Bearer " + key);
            } else if (!options.allowLoopbackHttp() || !"http".equalsIgnoreCase(options.endpoint().getScheme())) {
                throw failure("Native model API key environment is required");
            }
            exchange.check();
            exchange.future = client.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
            exchange.future.whenComplete((response, failure) -> {
                if (response != null) {
                    exchange.input = response.body();
                    if (closed.get() || exchange.stopped.get() != null || exchange.finished.getCount() == 0) exchange.stopIo();
                }
            });
            watchdog = Thread.ofVirtual().name("native-model-watchdog").start(exchange::watch);
            HttpResponse<InputStream> response = headers(exchange);
            exchange.input = response.body();
            exchange.check();
            if (response.statusCode() != 200) {
                throw failure("Native model HTTP request failed (status " + response.statusCode() + ")");
            }
            String contentType = response.headers().firstValue("Content-Type").orElse("");
            if (!contentType.toLowerCase(Locale.ROOT).split(";", 2)[0].trim().equals("text/event-stream")) {
                throw failure("Native model response is not an SSE stream");
            }
            Accumulator accumulator = new Accumulator(tools, maxCompletionTokens, textDelta);
            Turn turn = read(exchange, accumulator);
            exchange.check();
            return turn;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Native model exchange interrupted");
        } catch (IOException | ExecutionException transport) {
            exchange.check();
            throw failure("Native model transport failed");
        } finally {
            boolean stopped = watchdog == null;
            boolean interrupted = Thread.interrupted();
            try {
                exchange.stopIo();
                if (watchdog != null) {
                    watchdog.interrupt();
                    try { stopped = watchdog.join(Duration.ofSeconds(2)); }
                    catch (InterruptedException stop) { interrupted = true; }
                }
            } finally {
                active.compareAndSet(exchange, null);
                exchange.finished.countDown();
                if (interrupted) Thread.currentThread().interrupt();
            }
            if (!stopped) throw new RuntimeCleanupException("Native model watchdog cleanup is unconfirmed");
        }
    }

    private HttpResponse<InputStream> headers(Exchange exchange)
            throws InterruptedException, ExecutionException {
        while (true) {
            exchange.check();
            try { return exchange.future.get(50, TimeUnit.MILLISECONDS); }
            catch (TimeoutException waiting) { /* The exchange watchdog also covers response body stalls. */ }
            catch (CancellationException canceled) { exchange.check(); throw canceled; }
        }
    }

    /** Exact wire-body measurement before a model intent is committed or a request is sent. */
    static int requestBytes(NativeOptions options, List<Message> messages, List<ToolDefinition> tools,
                            int completionBudget) {
        return requestBytes(options, messages, List.of(), tools, completionBudget);
    }

    static int requestBytes(NativeOptions options, List<Message> messages, List<RunImage> images,
                            List<ToolDefinition> tools, int completionBudget) {
        return request(options, messages, images, tools, completionBudget, false).length;
    }

    private static byte[] request(NativeOptions options, List<Message> messages, List<RunImage> images,
                                  List<ToolDefinition> tools, int completionBudget, boolean enforceBudget) {
        if (messages == null || messages.isEmpty() || messages.size() > 1024 || tools == null) {
            throw failure("Native model request structure is invalid");
        }
        if (tools.size() > MAX_TOOL_DEFINITIONS) throw failure("Native model tool catalog exceeds 128 definitions");
        ObjectNode root = JSON.createObjectNode().put("model", options.model()).put("stream", true)
                .put("store", false).put("max_completion_tokens", completionBudget);
        root.putObject("stream_options").put("include_usage", true);
        ArrayNode encodedMessages = root.putArray("messages");
        long inputChars = 0;
        boolean attachedImages = images.isEmpty();
        for (Message message : messages) {
            if (!Set.of("system", "user", "assistant", "tool").contains(message.role())) {
                throw failure("Native model message role is unsupported");
            }
            ObjectNode encoded = encodedMessages.addObject().put("role", message.role());
            if (!attachedImages && message.role().equals("user")) {
                if (message.content() == null || message.content().isBlank() || !message.toolCalls().isEmpty())
                    throw failure("Native image input requires an original text task");
                requireUnicode(message.content());
                inputChars += message.content().length();
                ArrayNode parts = encoded.putArray("content");
                parts.addObject().put("type", "text").put("text", message.content());
                for (RunImage image : images) {
                    String url = image.dataUrl();
                    inputChars += url.length();
                    parts.addObject().put("type", "image_url").putObject("image_url").put("url", url);
                }
                attachedImages = true;
            } else if (message.content() == null) encoded.putNull("content");
            else {
                requireUnicode(message.content());
                inputChars += message.content().length();
                encoded.put("content", message.content());
            }
            if (message.role().equals("tool")) {
                requireIdentifier(message.toolCallId(), 128);
                encoded.put("tool_call_id", message.toolCallId());
            } else if (message.toolCallId() != null) throw failure("Native model message has an unexpected tool result id");
            if (!message.toolCalls().isEmpty()) {
                if (!message.role().equals("assistant") || message.toolCalls().size() > MAX_CALLS) {
                    throw failure("Native model message has invalid tool calls");
                }
                ArrayNode calls = encoded.putArray("tool_calls");
                for (ToolCall call : message.toolCalls()) {
                    requireIdentifier(call.id(), 128); requireIdentifier(call.name(), 64);
                    requireArguments(call.arguments()); inputChars += call.arguments().length();
                    calls.addObject().put("id", call.id()).put("type", "function")
                            .putObject("function").put("name", call.name()).put("arguments", call.arguments());
                }
            }
            if (enforceBudget && inputChars > options.maxRequestBytes()) throw failure("Native model request exceeds the byte budget");
        }
        if (!attachedImages) throw failure("Native image input has no user message");
        if (!tools.isEmpty()) {
            ArrayNode encodedTools = root.putArray("tools");
            Set<String> names = new HashSet<>();
            for (ToolDefinition tool : tools) {
                requireIdentifier(tool.name(), 64); requireUnicode(tool.description());
                JsonNode parameters = tool.parameters();
                if (!names.add(tool.name()) || !parameters.isObject()) throw failure("Native model tool definitions are invalid");
                encodedTools.addObject().put("type", "function").putObject("function")
                        .put("name", tool.name()).put("description", tool.description())
                        .put("strict", "object".equals(parameters.path("type").asText())
                                && strictSchema(parameters, 0, new int[3]))
                        .set("parameters", parameters);
            }
            root.put("tool_choice", "auto").put("parallel_tool_calls", false);
        }
        try {
            byte[] encoded = JSON.writeValueAsBytes(root);
            if (enforceBudget && encoded.length > options.maxRequestBytes()) throw failure("Native model request exceeds the byte budget");
            return encoded;
        } catch (IOException malformed) { throw failure("Native model request cannot be encoded"); }
    }

    /**
     * Conservative recognition of the strict subset, never a rewrite of an MCP schema. Optional
     * properties, open objects and unrecognized keywords stay non-strict and retain local validation.
     * See https://developers.openai.com/api/docs/guides/function-calling#strict-mode.
     */
    private static boolean strictSchema(JsonNode schema, int depth, int[] bounds) {
        // Keep this recognized subset below the provider's nesting/property/enum/string limits.
        if (schema == null || !schema.isObject() || depth >= 10 || ++bounds[0] > 1000) return false;
        String type = schema.path("type").asText();
        Set<String> keys = switch (type) {
            case "object" -> Set.of("type", "description", "properties", "required", "additionalProperties");
            case "array" -> Set.of("type", "description", "items");
            case "string", "integer", "number", "boolean" -> Set.of("type", "description", "enum");
            default -> Set.of();
        };
        if (keys.isEmpty() || schema.has("description") && !schema.get("description").isTextual()) return false;
        var fields = schema.fieldNames();
        while (fields.hasNext()) if (!keys.contains(fields.next())) return false;
        if (type.equals("object")) {
            JsonNode properties = schema.get("properties"), required = schema.get("required");
            if (!schema.path("additionalProperties").isBoolean() || schema.path("additionalProperties").booleanValue()
                    || properties == null || !properties.isObject() || required == null || !required.isArray()
                    || required.size() != properties.size()) return false;
            Set<String> names = new HashSet<>();
            for (JsonNode name : required) {
                if (!name.isTextual() || !properties.has(name.textValue()) || !names.add(name.textValue())) return false;
            }
            var entries = properties.fields();
            while (entries.hasNext()) {
                var entry = entries.next();
                bounds[2] += entry.getKey().length();
                if (bounds[2] > 120_000 || !strictSchema(entry.getValue(), depth + 1, bounds)) return false;
            }
        } else if (type.equals("array")) {
            return strictSchema(schema.get("items"), depth + 1, bounds);
        } else if (schema.has("enum")) {
            JsonNode values = schema.get("enum");
            if (!values.isArray() || values.isEmpty() || values.size() > 250
                    || (bounds[1] += values.size()) > 1000) return false;
            Set<JsonNode> unique = new HashSet<>();
            for (JsonNode value : values) {
                boolean matches = switch (type) {
                    case "string" -> value.isTextual();
                    case "integer" -> value.isIntegralNumber();
                    case "number" -> value.isNumber();
                    case "boolean" -> value.isBoolean();
                    default -> false;
                };
                if (!matches || !unique.add(value)) return false;
                if (value.isTextual()) bounds[2] += value.textValue().length();
                if (bounds[2] > 120_000) return false;
            }
        }
        return true;
    }

    private Turn read(Exchange exchange, Accumulator accumulator) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        StringBuilder data = new StringBuilder();
        int eventBytes = 0;
        long totalBytes = 0;
        byte[] buffer = new byte[8192];
        for (int read; (read = exchange.input.read(buffer)) != -1;) {
            exchange.check();
            totalBytes += read;
            if (totalBytes > options.maxResponseBytes()) throw failure("Native model response exceeds the byte budget");
            for (int i = 0; i < read; i++) {
                int value = buffer[i] & 0xff;
                if (value == '\n') {
                    byte[] bytes = line.toByteArray();
                    int length = bytes.length;
                    if (length > 0 && bytes[length - 1] == '\r') length--;
                    String text = utf8(bytes, length);
                    line.reset();
                    if (text.isEmpty()) {
                        if (!data.isEmpty()) {
                            String frame = data.substring(0, data.length() - 1);
                            data.setLength(0); eventBytes = 0;
                            if (frame.equals("[DONE]")) return accumulator.finish();
                            accumulator.accept(frame);
                        }
                    } else if (text.startsWith("data:") || text.equals("data")) {
                        String field = text.length() == 4 ? "" : text.substring(5);
                        if (field.startsWith(" ")) field = field.substring(1);
                        data.append(field).append('\n');
                        eventBytes += bytes.length + 1;
                        if (eventBytes > MAX_EVENT_BYTES) throw failure("Native model SSE event exceeds the size limit");
                    } else if (!text.startsWith(":") && !text.equals("event: message")) {
                        throw failure("Native model SSE field is unsupported");
                    }
                } else {
                    if (line.size() >= MAX_EVENT_BYTES) throw failure("Native model SSE line exceeds the size limit");
                    line.write(value);
                }
            }
        }
        exchange.check();
        throw failure("Native model stream ended before complete accounting and DONE");
    }

    private final class Accumulator {
        private final Set<String> allowedTools = new HashSet<>();
        private final int completionBudget;
        private final Consumer<String> textDelta;
        private final StringBuilder text = new StringBuilder();
        private final Map<Integer, CallParts> calls = new TreeMap<>();
        private String responseId;
        private String responseModel;
        private String finishReason;
        private Usage usage;

        Accumulator(List<ToolDefinition> tools, int completionBudget, Consumer<String> textDelta) {
            tools.forEach(tool -> allowedTools.add(tool.name()));
            this.completionBudget = completionBudget; this.textDelta = textDelta;
        }

        void accept(String frame) {
            JsonNode chunk = parse(frame);
            if (!chunk.isObject() || chunk.hasNonNull("error") || !textual(chunk, "object").equals("chat.completion.chunk")) {
                throw failure("Native model stream contains an invalid completion chunk");
            }
            String id = textual(chunk, "id"), model = textual(chunk, "model");
            if (id.isBlank() || id.length() > 256 || model.isBlank() || model.length() > 256) throw failure("Native model response identity is invalid");
            if (responseId == null) { responseId = id; responseModel = model; }
            else if (!responseId.equals(id) || !responseModel.equals(model)) throw failure("Native model response identity changed");
            JsonNode choices = chunk.get("choices");
            if (choices == null || !choices.isArray() || choices.size() > 1) throw failure("Native model requires one response choice");
            if (usage != null) throw failure("Native model emitted data after final usage");
            if (choices.size() == 1) {
                if (finishReason != null) throw failure("Native model emitted a choice after its finish reason");
                JsonNode choice = choices.get(0);
                if (!choice.isObject() || !choice.path("index").isIntegralNumber()
                        || !choice.path("index").canConvertToInt() || choice.path("index").asInt(-1) != 0) {
                    throw failure("Native model choice index is invalid");
                }
                choice.fieldNames().forEachRemaining(field -> {
                    if (!Set.of("index", "delta", "finish_reason", "logprobs").contains(field)) {
                        throw failure("Native model choice contains an unsupported output type");
                    }
                });
                JsonNode delta = choice.get("delta");
                if (delta == null || !delta.isObject()) throw failure("Native model delta is invalid");
                delta.fieldNames().forEachRemaining(field -> {
                    if (!Set.of("role", "content", "tool_calls", "refusal").contains(field)) {
                        throw failure("Native model delta contains an unsupported output type");
                    }
                });
                if (delta.hasNonNull("role") && !textual(delta, "role").equals("assistant")) throw failure("Native model response role is invalid");
                if (delta.hasNonNull("refusal") && !textual(delta, "refusal").isEmpty()) throw failure("Native model declined the request");
                if (delta.hasNonNull("content")) {
                    String part = textual(delta, "content");
                    if ((long) text.length() + part.length() > options.maxOutputChars()) throw failure("Native model text exceeds the output budget");
                    text.append(part);
                    if (!part.isEmpty()) textDelta.accept(part);
                }
                if (delta.hasNonNull("tool_calls")) acceptCalls(delta.get("tool_calls"));
                if (choice.hasNonNull("finish_reason")) {
                    finishReason = textual(choice, "finish_reason");
                    if (!finishReason.equals("stop") && !finishReason.equals("tool_calls")) {
                        throw failure("Native model did not complete normally (truncated, filtered or unsupported finish)");
                    }
                }
            } else if (finishReason == null) throw failure("Native model usage arrived before a finished choice");
            if (chunk.hasNonNull("usage")) {
                if (finishReason == null) throw failure("Native model usage arrived before its finish reason");
                JsonNode counts = chunk.get("usage");
                try { usage = new Usage(integer(counts, "prompt_tokens"), integer(counts, "completion_tokens"), integer(counts, "total_tokens")); }
                catch (IllegalArgumentException invalid) { throw failure("Native model token accounting is invalid"); }
                if (usage.completionTokens() > completionBudget) throw failure("Native model exceeded the requested completion budget");
            } else if (choices.isEmpty()) throw failure("Native model empty chunk has no usage");
        }

        private void acceptCalls(JsonNode pieces) {
            if (!pieces.isArray() || pieces.size() > MAX_CALLS) throw failure("Native model tool delta is invalid");
            Set<Integer> seen = new HashSet<>();
            for (JsonNode piece : pieces) {
                if (!piece.isObject() || !piece.path("index").isIntegralNumber() || !piece.path("index").canConvertToInt()) {
                    throw failure("Native model tool index is invalid");
                }
                int index = piece.path("index").intValue();
                if (index < 0 || index >= MAX_CALLS || !seen.add(index)) throw failure("Native model tool index is invalid or duplicated");
                piece.fieldNames().forEachRemaining(field -> {
                    if (!Set.of("index", "id", "type", "function").contains(field)) throw failure("Native model tool delta has unsupported fields");
                });
                CallParts parts = calls.computeIfAbsent(index, ignored -> new CallParts());
                if (piece.hasNonNull("id")) {
                    String id = textual(piece, "id"); requireIdentifier(id, 128);
                    if (parts.id != null) throw failure("Native model tool identity was repeated");
                    parts.id = id;
                }
                if (piece.hasNonNull("type")) {
                    if (!textual(piece, "type").equals("function") || parts.typeSeen) throw failure("Native model tool type is unsupported or repeated");
                    parts.typeSeen = true;
                }
                if (piece.hasNonNull("function")) {
                    JsonNode function = piece.get("function");
                    if (!function.isObject()) throw failure("Native model tool function is invalid");
                    function.fieldNames().forEachRemaining(field -> {
                        if (!Set.of("name", "arguments").contains(field)) throw failure("Native model tool function has unsupported fields");
                    });
                    if (function.hasNonNull("name")) {
                        parts.name.append(textual(function, "name"));
                        if (parts.name.length() > 64) throw failure("Native model tool name is too long");
                    }
                    if (function.hasNonNull("arguments")) {
                        parts.arguments.append(textual(function, "arguments"));
                        if (parts.arguments.length() > MAX_ARGUMENT_CHARS) throw failure("Native model tool arguments exceed the size limit");
                    }
                }
            }
        }

        Turn finish() {
            if (finishReason == null || usage == null) throw failure("Native model stream omitted its finish reason or usage");
            if (finishReason.equals("stop") != calls.isEmpty()) throw failure("Native model finish reason does not match its tool calls");
            List<ToolCall> completed = new ArrayList<>();
            Set<String> ids = new HashSet<>();
            int expectedIndex = 0;
            for (var entry : calls.entrySet()) {
                CallParts parts = entry.getValue();
                if (entry.getKey() != expectedIndex++ || !parts.typeSeen) throw failure("Native model tool call is incomplete");
                requireIdentifier(parts.id, 128); requireIdentifier(parts.name.toString(), 64);
                if (!ids.add(parts.id) || !allowedTools.contains(parts.name.toString())) throw failure("Native model tool id is duplicated or its tool is unavailable");
                requireArguments(parts.arguments.toString());
                completed.add(new ToolCall(parts.id, parts.name.toString(), parts.arguments.toString()));
            }
            return new Turn(text.toString(), completed, usage);
        }
    }

    private static final class CallParts {
        String id;
        boolean typeSeen;
        final StringBuilder name = new StringBuilder();
        final StringBuilder arguments = new StringBuilder();
    }

    private final class Exchange {
        final CancellationToken cancellation;
        final Thread owner = Thread.currentThread();
        final long began = System.nanoTime();
        final CountDownLatch finished = new CountDownLatch(1);
        final AtomicReference<String> stopped = new AtomicReference<>();
        volatile CompletableFuture<HttpResponse<InputStream>> future;
        volatile InputStream input;
        Exchange(CancellationToken cancellation) { this.cancellation = cancellation; }

        void check() {
            if (closed.get() || cancellation.isCancellationRequested() || owner.isInterrupted()) stopped.compareAndSet(null, "canceled");
            if (System.nanoTime() - began >= options.requestTimeout().toNanos()) stopped.compareAndSet(null, "timeout");
            String reason = stopped.get();
            if (reason != null) {
                stopIo();
                if (reason.equals("canceled")) throw new CancellationException("Native model exchange canceled");
                throw failure("Native model request timed out");
            }
        }

        void watch() {
            try {
                while (finished.getCount() != 0) { check(); Thread.sleep(25); }
            } catch (InterruptedException stoppedWatching) {
                Thread.currentThread().interrupt();
            } catch (CancellationException | NativeModelException stoppedExchange) { /* The owner observes the same reason. */ }
        }

        void stopIo() {
            CompletableFuture<?> pending = future;
            if (pending != null) pending.cancel(true);
            InputStream body = input;
            if (body != null) try { body.close(); } catch (IOException ignored) { }
        }
    }

    @Override public void close() {
        closed.set(true);
        Exchange exchange = active.get();
        boolean interrupted = Thread.interrupted();
        boolean exchangeStopped = true;
        boolean clientStopped = false;
        try {
            if (exchange != null) {
                exchange.stopped.compareAndSet(null, "canceled"); exchange.stopIo();
                if (exchange.owner != Thread.currentThread()) {
                    exchangeStopped = false;
                    try { exchangeStopped = exchange.finished.await(2, TimeUnit.SECONDS); }
                    catch (InterruptedException stop) { interrupted = true; }
                }
            }
            client.shutdownNow();
            try { clientStopped = client.awaitTermination(Duration.ofSeconds(2)); }
            catch (InterruptedException stop) { interrupted = true; }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
        if (!exchangeStopped || !clientStopped) throw new RuntimeCleanupException("Native model local HTTP cleanup is unconfirmed");
    }

    private static JsonNode parse(String text) {
        try {
            JsonNode value = JSON.readTree(text);
            if (value == null) throw failure("Native model JSON is empty");
            validateUnicode(value);
            return value;
        } catch (IOException invalid) { throw failure("Native model JSON is malformed"); }
    }

    private static void requireArguments(String arguments) {
        if (arguments == null || arguments.length() > MAX_ARGUMENT_CHARS || !parse(arguments).isObject()) {
            throw failure("Native model tool arguments must be a bounded JSON object");
        }
    }

    private static String textual(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual()) throw failure("Native model string field is invalid");
        String text = value.textValue(); requireUnicode(text); return text;
    }

    private static long integer(JsonNode node, String field) {
        if (node == null || !node.isObject()) throw failure("Native model token accounting is invalid");
        JsonNode value = node.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0) {
            throw failure("Native model token accounting is invalid");
        }
        return value.longValue();
    }

    private static void requireIdentifier(String value, int maximum) {
        if (value == null || value.isEmpty() || value.length() > maximum || !value.matches("[A-Za-z0-9_-]+")) {
            throw failure("Native model tool identifier is invalid");
        }
    }

    private static void validateUnicode(JsonNode value) {
        if (value.isTextual()) requireUnicode(value.textValue());
        if (value.isObject()) value.fieldNames().forEachRemaining(OpenAiChatModel::requireUnicode);
        if (value.isContainerNode()) value.forEach(OpenAiChatModel::validateUnicode);
    }

    private static void requireUnicode(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i >= text.length() || !Character.isLowSurrogate(text.charAt(i))) throw failure("Native model text contains invalid Unicode");
            } else if (Character.isLowSurrogate(c)) throw failure("Native model text contains invalid Unicode");
        }
    }

    private static String utf8(byte[] bytes, int length) {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes, 0, length)).toString();
        } catch (CharacterCodingException malformed) { throw failure("Native model stream contains invalid UTF-8"); }
    }

    private static NativeModelException failure(String message) { return new NativeModelException(message); }
}
