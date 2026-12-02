package io.execvori.runtime.nativeapi;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.execvori.runtime.spi.CancellationSource;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.RuntimeCleanupException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class OpenAiChatModelTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<NativeModel.Message> MESSAGES = List.of(new NativeModel.Message("user", "A synthetic fixture task", List.of(), null));

    @Test
    void streamsUnicodeTextAndRequestsBoundedAccountedGenerationWithoutProviderStorage() throws Exception {
        AtomicReference<JsonNode> request = new AtomicReference<>();
        AtomicReference<String> authorization = new AtomicReference<>();
        String response = ": keepalive\n\n"
                + chunk("{\"role\":\"assistant\",\"content\":\"你好 \"}", null)
                + chunk("{\"content\":\"🌏\"}", "stop") + usage(20, 10) + done();
        try (Fixture fixture = new Fixture(exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            request.set(JSON.readTree(exchange.getRequestBody()));
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
            exchange.sendResponseHeaders(200, 0);
            byte[] bytes = response.replace("\n", "\r\n").getBytes(StandardCharsets.UTF_8);
            // Actual byte boundaries split multibyte Unicode and JSON as a network stream may do.
            for (byte value : bytes) { exchange.getResponseBody().write(value); exchange.getResponseBody().flush(); }
            exchange.close();
        }); OpenAiChatModel model = new OpenAiChatModel(options(fixture.uri(), Duration.ofSeconds(3), 8192, 8192, ""))) {
            List<String> deltas = new ArrayList<>();
            NativeModel.Turn turn = model.stream(MESSAGES, List.of(), 64, deltas::add, CancellationToken.NONE);
            assertEquals("你好 🌏", turn.text()); assertEquals(List.of("你好 ", "🌏"), deltas);
            assertEquals(new NativeModel.Usage(20, 10, 30), turn.usage()); assertTrue(turn.toolCalls().isEmpty());
            assertNull(authorization.get());
            assertTrue(request.get().path("stream").asBoolean());
            assertTrue(request.get().path("stream_options").path("include_usage").asBoolean());
            assertEquals(64, request.get().path("max_completion_tokens").asInt());
            assertFalse(request.get().path("store").asBoolean(true));
            assertFalse(request.get().has("temperature"));
            Thread.currentThread().interrupt();
            try { model.close(); assertTrue(Thread.currentThread().isInterrupted()); }
            finally { Thread.interrupted(); }
        }
    }

    @Test
    void assemblesFragmentedTypedToolsAndPreservesTheirCorrelationInTheNextRequest() throws Exception {
        AtomicInteger rounds = new AtomicInteger();
        AtomicReference<JsonNode> following = new AtomicReference<>();
        String tool = chunk("{\"role\":\"assistant\",\"tool_calls\":[{\"index\":0,\"id\":\"call_a\",\"type\":\"function\",\"function\":{\"name\":\"read_\",\"arguments\":\"{\\\"path\\\":\"}}]}", null)
                + chunk("{\"tool_calls\":[{\"index\":0,\"function\":{\"name\":\"file\",\"arguments\":\"\\\"notes.txt\\\"}\"}}]}", "tool_calls")
                + usage(20, 10) + done();
        try (Fixture fixture = new Fixture(exchange -> {
            JsonNode request = JSON.readTree(exchange.getRequestBody());
            if (rounds.getAndIncrement() == 0) send(exchange, 200, tool);
            else { following.set(request); send(exchange, 200, textResponse("Reviewed.")); }
        }); OpenAiChatModel model = new OpenAiChatModel(options(fixture.uri(), Duration.ofSeconds(3), 8192, 8192, ""))) {
            NativeModel.Turn first = model.stream(MESSAGES, tools(), 64, ignored -> {}, CancellationToken.NONE);
            assertEquals(List.of(new NativeModel.ToolCall("call_a", "read_file", "{\"path\":\"notes.txt\"}")), first.toolCalls());
            List<NativeModel.Message> next = new ArrayList<>(MESSAGES);
            next.add(new NativeModel.Message("assistant", first.text(), first.toolCalls(), null));
            next.add(new NativeModel.Message("tool", "synthetic notes", List.of(), "call_a"));
            assertEquals("Reviewed.", model.stream(next, tools(), 64, ignored -> {}, CancellationToken.NONE).text());
            JsonNode messages = following.get().path("messages");
            assertEquals("call_a", messages.get(1).path("tool_calls").get(0).path("id").asText());
            assertEquals("read_file", messages.get(1).path("tool_calls").get(0).path("function").path("name").asText());
            assertEquals("call_a", messages.get(2).path("tool_call_id").asText());
            assertTrue(following.get().path("tools").get(0).path("function").path("strict").asBoolean());
            assertFalse(following.get().path("parallel_tool_calls").asBoolean(true));
        }
    }

    @Test
    void preservesOptionalAndOpenMcpSchemasOnTheWireInsteadOfForcingStrictMode() throws Exception {
        List<NativeModel.ToolDefinition> definitions = new ArrayList<>(tools());
        List<String> schemas = List.of(
                """
                {"type":"object","properties":{"path":{"type":"string"}},"required":[],"additionalProperties":false}
                """,
                """
                {"type":"object","properties":{},"required":[]}
                """,
                """
                {"type":"object","properties":{"settings":{"type":"object","properties":{"mode":{"type":"string"}},"required":[],"additionalProperties":false}},"required":["settings"],"additionalProperties":false}
                """,
                """
                {"type":"object","properties":{"rows":{"type":"array","items":{"type":"object","properties":{},"required":[],"additionalProperties":true}}},"required":["rows"],"additionalProperties":false}
                """,
                """
                {"type":"object","properties":{"path":{"type":"string","default":"notes.txt"}},"required":["path"],"additionalProperties":false}
                """,
                """
                {"type":"object","properties":{"rows":{"type":"array","items":{"type":"object","properties":{"mode":{"type":"string","enum":["read","write"]}},"required":["mode"],"additionalProperties":false}}},"required":["rows"],"additionalProperties":false}
                """,
                """
                {"type":"object","properties":{},"required":[],"additionalProperties":{"type":"string"}}
                """
        );
        for (int i = 0; i < schemas.size(); i++) {
            JsonNode schema = JSON.readTree(schemas.get(i));
            McpSchema.validateSchema(schema);
            definitions.add(new NativeModel.ToolDefinition("mcp_fixture_" + i, "Synthetic MCP schema", schema));
        }
        List<Boolean> expectedStrict = List.of(true, false, false, false, false, false, true, false);
        AtomicReference<JsonNode> wire = new AtomicReference<>();
        try (Fixture fixture = new Fixture(exchange -> {
            wire.set(JSON.readTree(exchange.getRequestBody())); send(exchange, 200, textResponse("ok"));
        }); OpenAiChatModel model = new OpenAiChatModel(options(fixture.uri(), Duration.ofSeconds(3), 16384, 8192, ""))) {
            assertEquals("ok", model.stream(MESSAGES, definitions, 64, ignored -> {}, CancellationToken.NONE).text());
            JsonNode encoded = wire.get().path("tools");
            assertEquals(definitions.size(), encoded.size());
            for (int i = 0; i < definitions.size(); i++) {
                JsonNode function = encoded.get(i).path("function");
                assertTrue(function.path("strict").isBoolean());
                assertEquals(expectedStrict.get(i).booleanValue(), function.path("strict").booleanValue(), definitions.get(i).name());
                assertEquals(definitions.get(i).parameters(), function.get("parameters"), definitions.get(i).name());
            }
            // Omitting an optional field and supplying an open object's extra field remain legal.
            McpSchema.validateArguments(encoded.get(1).path("function").path("parameters"), JSON.readTree("{}"));
            McpSchema.validateArguments(encoded.get(2).path("function").path("parameters"), JSON.readTree("{\"extra\":42}"));
            assertFalse(wire.get().path("parallel_tool_calls").asBoolean(true));
        }
    }

    @Test
    void catalogCapacityIsSeparateFromResponseCallsAndMeasuredAgainstTheWireBudget() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        AtomicReference<byte[]> wire = new AtomicReference<>();
        try (Fixture fixture = new Fixture(exchange -> {
            requests.incrementAndGet();
            byte[] request = exchange.getRequestBody().readAllBytes(); wire.set(request);
            JsonNode definitions = JSON.readTree(request).path("tools");
            String lastName = definitions.get(definitions.size() - 1).path("function").path("name").asText();
            send(exchange, 200, toolChunk(lastName, "{\"path\":\"notes.txt\"}", "tool_calls") + usage(20, 10) + done());
        })) {
            NativeOptions settings = options(fixture.uri(), Duration.ofSeconds(3), 65536, 8192, "");
            try (OpenAiChatModel model = new OpenAiChatModel(settings)) {
                // The configured maximum is 64 combined MCP tools + three file tools, command and skill.
                for (int size : List.of(69, 128)) {
                    List<NativeModel.ToolDefinition> catalog = catalog(size);
                    NativeModel.Turn turn = model.stream(MESSAGES, catalog, 64, ignored -> {}, CancellationToken.NONE);
                    assertEquals(size, JSON.readTree(wire.get()).path("tools").size());
                    assertEquals("tool_" + (size - 1), turn.toolCalls().getFirst().name());
                    assertEquals(wire.get().length, OpenAiChatModel.requestBytes(settings, MESSAGES, catalog, 64));
                }
                NativeModelException overflow = assertThrows(NativeModelException.class,
                        () -> model.stream(MESSAGES, catalog(129), 64, ignored -> {}, CancellationToken.NONE));
                assertTrue(overflow.getMessage().contains("catalog"));
                assertThrows(NativeModelException.class, () -> OpenAiChatModel.requestBytes(settings, MESSAGES, catalog(129), 64));
            }
            NativeOptions small = options(fixture.uri(), Duration.ofSeconds(3), 1024, 8192, "");
            assertTrue(OpenAiChatModel.requestBytes(small, MESSAGES, catalog(69), 64) > small.maxRequestBytes());
            try (OpenAiChatModel model = new OpenAiChatModel(small)) {
                assertThrows(NativeModelException.class,
                        () -> model.stream(MESSAGES, catalog(69), 64, ignored -> {}, CancellationToken.NONE));
            }
            assertEquals(2, requests.get(), "Oversized catalogs and wire bodies must fail before HTTP");
        }
    }

    @Test
    void aLargerCatalogStillRefusesMoreThanThirtyTwoCallsInAResponseOrHistory() throws Exception {
        List<String> responses = List.of(
                chunk(toolBatch(0, 32), "tool_calls") + usage(20, 10) + done(),
                chunk(toolBatch(0, 33), "tool_calls") + usage(20, 10) + done(),
                chunk(toolBatch(0, 32), null) + chunk(toolBatch(32, 1), "tool_calls") + usage(20, 10) + done());
        AtomicInteger requests = new AtomicInteger();
        try (Fixture fixture = new Fixture(exchange -> {
            exchange.getRequestBody().readAllBytes(); send(exchange, 200, responses.get(requests.getAndIncrement()));
        }); OpenAiChatModel model = new OpenAiChatModel(options(fixture.uri(), Duration.ofSeconds(3), 65536, 65536, ""))) {
            List<NativeModel.ToolDefinition> catalog = catalog(69);
            NativeModel.Turn bounded = model.stream(MESSAGES, catalog, 64, ignored -> {}, CancellationToken.NONE);
            assertEquals(32, bounded.toolCalls().size());
            for (int i = 0; i < 2; i++) {
                assertThrows(NativeModelException.class,
                        () -> model.stream(MESSAGES, catalog, 64, ignored -> {}, CancellationToken.NONE));
            }
            List<NativeModel.ToolCall> excessive = new ArrayList<>(bounded.toolCalls());
            excessive.add(new NativeModel.ToolCall("call_32", "tool_68", "{\"path\":\"notes.txt\"}"));
            List<NativeModel.Message> history = new ArrayList<>(MESSAGES);
            history.add(new NativeModel.Message("assistant", "", excessive, null));
            assertThrows(NativeModelException.class,
                    () -> model.stream(history, catalog, 64, ignored -> {}, CancellationToken.NONE));
            assertEquals(3, requests.get(), "An excessive history batch must be refused before HTTP");
        }
    }

    @Test
    void incompleteAmbiguousTruncatedOrUnaccountedStreamsNeverYieldAnExecutableTurn() throws Exception {
        String valid = textResponse("ok");
        List<String> invalid = List.of(
                chunk("{\"content\":\"partial\"}", "stop") + done(),
                chunk("{\"content\":\"partial\"}", "stop") + usage(20, 10),
                done(),
                toolChunk("read_file", "{\"path\":\"x\"}", "stop") + usage(20, 10) + done(),
                chunk("{}", "tool_calls") + usage(20, 10) + done(),
                toolChunk("read_file", "{\"path\":\"x\"}", "length") + usage(20, 10) + done(),
                valid.replace("\"index\":0", "\"index\":4294967296"),
                valid.replace("\"delta\":", "\"message\":{},\"delta\":"),
                toolChunk("read_file", "{\"path\":\"x\",\"path\":\"y\"}", "tool_calls") + usage(20, 10) + done(),
                toolChunk("read_file", "{} {}", "tool_calls") + usage(20, 10) + done(),
                toolChunk("unknown_tool", "{}", "tool_calls") + usage(20, 10) + done(),
                chunk("{\"content\":\"ok\"}", "stop") + usage(20, 65) + done(),
                chunk("{\"content\":\"ok\"}", "stop") + usage(20, 10).replace("chat_fixture", "different_id") + done(),
                valid.replace("\"total_tokens\":30", "\"total_tokens\":29"),
                valid.replace("\"content\":\"ok\"", "\"content\":\"\\ud800\""),
                valid.replace("\"content\":\"ok\"", "\"content\":\"ok\",\"reasoning_content\":\"unsupported\""),
                valid.replace("\"content\":\"ok\"", "\"content\":\"ok\",\"content\":\"duplicate\""),
                valid.replace("data: [DONE]", "data: {} {}")
        );
        for (int i = 0; i < invalid.size(); i++) {
            String response = invalid.get(i);
            try (Fixture fixture = new Fixture(exchange -> send(exchange, 200, response));
                 OpenAiChatModel model = new OpenAiChatModel(options(fixture.uri(), Duration.ofSeconds(3), 8192, 8192, ""))) {
                assertThrows(NativeModelException.class, () -> model.stream(MESSAGES, tools(), 64, ignored -> {}, CancellationToken.NONE), "case " + i);
            }
        }
    }

    @Test
    void duplicateToolIdsAndSparseIndicesAreRejectedBeforeAnyToolIsReturned() throws Exception {
        String one = "{\"index\":0,\"id\":\"call_same\",\"type\":\"function\",\"function\":{\"name\":\"read_file\",\"arguments\":\"{}\"}}";
        for (String pieces : List.of(one + "," + one.replace("\"index\":0", "\"index\":1"), one.replace("\"index\":0", "\"index\":2"))) {
            String response = chunk("{\"tool_calls\":[" + pieces + "]}", "tool_calls") + usage(20, 10) + done();
            try (Fixture fixture = new Fixture(exchange -> send(exchange, 200, response));
                 OpenAiChatModel model = new OpenAiChatModel(options(fixture.uri(), Duration.ofSeconds(3), 8192, 8192, ""))) {
                assertThrows(NativeModelException.class, () -> model.stream(MESSAGES, tools(), 64, ignored -> {}, CancellationToken.NONE));
            }
        }
    }

    @Test
    void neverFollowsRedirectsRetriesOrRetainsProviderErrorBodies() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        try (Fixture fixture = new Fixture(exchange -> {
            requests.incrementAndGet();
            exchange.getResponseHeaders().set("Location", "/unexpected-destination");
            send(exchange, 302, "PRIVATE_PROVIDER_ERROR_CONTENT");
        }); OpenAiChatModel model = new OpenAiChatModel(options(fixture.uri(), Duration.ofSeconds(3), 8192, 8192, ""))) {
            NativeModelException failure = assertThrows(NativeModelException.class,
                    () -> model.stream(MESSAGES, List.of(), 64, ignored -> {}, CancellationToken.NONE));
            assertEquals("Native model HTTP request failed (status 302)", failure.getMessage());
            assertNull(failure.getCause()); assertEquals(1, requests.get());
        }
    }

    @Test
    void configuredButMissingKeyFailsBeforeOpeningEvenALoopbackConnection() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        String environment = "EXECVORI_UNDEFINED_FIXTURE_KEY_7B68604";
        assertNull(System.getenv(environment));
        try (Fixture fixture = new Fixture(exchange -> { requests.incrementAndGet(); send(exchange, 200, textResponse("ok")); });
             OpenAiChatModel model = new OpenAiChatModel(options(fixture.uri(), Duration.ofSeconds(3), 8192, 8192, environment))) {
            assertThrows(NativeModelException.class, () -> model.stream(MESSAGES, List.of(), 64, ignored -> {}, CancellationToken.NONE));
            assertEquals(0, requests.get());
        }
    }

    @Test
    void requestAndResponseBytesHaveIndependentLocalLimits() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        try (Fixture fixture = new Fixture(exchange -> { requests.incrementAndGet(); send(exchange, 200, ":" + "x".repeat(2048) + "\n\n"); });
             OpenAiChatModel model = new OpenAiChatModel(options(fixture.uri(), Duration.ofSeconds(3), 1024, 1024, ""))) {
            List<NativeModel.Message> huge = List.of(new NativeModel.Message("user", "x".repeat(2048), List.of(), null));
            assertThrows(NativeModelException.class, () -> model.stream(huge, List.of(), 64, ignored -> {}, CancellationToken.NONE));
            assertEquals(0, requests.get());
            assertThrows(NativeModelException.class, () -> model.stream(MESSAGES, List.of(), 64, ignored -> {}, CancellationToken.NONE));
            assertEquals(1, requests.get());
        }
    }

    @Test
    void rejectsInvalidUtf8AndWrongResponseContentType() throws Exception {
        for (boolean wrongType : List.of(false, true)) {
            try (Fixture fixture = new Fixture(exchange -> {
                exchange.getResponseHeaders().set("Content-Type", wrongType ? "application/json" : "text/event-stream");
                exchange.sendResponseHeaders(200, 0);
                exchange.getResponseBody().write(new byte[] {'d', 'a', 't', 'a', ':', ' ', (byte) 0xc3, 0x28, '\n', '\n'});
                exchange.close();
            }); OpenAiChatModel model = new OpenAiChatModel(options(fixture.uri(), Duration.ofSeconds(3), 8192, 8192, ""))) {
                assertThrows(NativeModelException.class, () -> model.stream(MESSAGES, List.of(), 64, ignored -> {}, CancellationToken.NONE));
            }
        }
    }

    @Test
    void cancellationUnblocksBothHeaderAndBodyStalls() throws Exception {
        for (boolean bodyStarted : List.of(false, true)) {
            CountDownLatch observed = new CountDownLatch(1), release = new CountDownLatch(1);
            CancellationSource cancellation = new CancellationSource();
            try (Fixture fixture = new Fixture(exchange -> {
                if (bodyStarted) {
                    exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                    exchange.sendResponseHeaders(200, 0);
                    exchange.getResponseBody().write(": waiting\n\n".getBytes(StandardCharsets.UTF_8));
                    exchange.getResponseBody().flush();
                }
                observed.countDown(); await(release); exchange.close();
            }); OpenAiChatModel model = new OpenAiChatModel(options(fixture.uri(), Duration.ofSeconds(10), 8192, 8192, ""))) {
                CompletableFuture<NativeModel.Turn> result = CompletableFuture.supplyAsync(
                        () -> model.stream(MESSAGES, List.of(), 64, ignored -> {}, cancellation));
                try {
                    assertTrue(observed.await(3, TimeUnit.SECONDS)); cancellation.cancel();
                    ExecutionException failure = assertThrows(ExecutionException.class, () -> result.get(3, TimeUnit.SECONDS));
                    assertInstanceOf(CancellationException.class, failure.getCause());
                } finally { release.countDown(); }
            }
        }
    }

    @Test
    void deadlineCoversStalledResponseBodyAndCloseObservesLocalReaderExit() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (Fixture fixture = new Fixture(exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write(": waiting\n\n".getBytes(StandardCharsets.UTF_8));
            exchange.getResponseBody().flush(); await(release); exchange.close();
        }); OpenAiChatModel model = new OpenAiChatModel(options(fixture.uri(), Duration.ofSeconds(1), 8192, 8192, ""))) {
            try {
                long began = System.nanoTime();
                NativeModelException failure = assertThrows(NativeModelException.class,
                        () -> model.stream(MESSAGES, List.of(), 64, ignored -> {}, CancellationToken.NONE));
                assertEquals("Native model request timed out", failure.getMessage());
                assertTrue(System.nanoTime() - began < Duration.ofSeconds(4).toNanos());
            } finally { release.countDown(); }
        }
    }

    @Test
    void blockedObserverMakesUnconfirmedLocalCleanupExplicit() throws Exception {
        CountDownLatch observerEntered = new CountDownLatch(1), release = new CountDownLatch(1);
        try (Fixture fixture = new Fixture(exchange -> send(exchange, 200, textResponse("callback")));
             OpenAiChatModel model = new OpenAiChatModel(options(fixture.uri(), Duration.ofSeconds(10), 8192, 8192, ""))) {
            CompletableFuture<NativeModel.Turn> result = CompletableFuture.supplyAsync(() -> model.stream(MESSAGES, List.of(), 64,
                    ignored -> { observerEntered.countDown(); await(release); }, CancellationToken.NONE));
            try {
                assertTrue(observerEntered.await(3, TimeUnit.SECONDS));
                assertThrows(RuntimeCleanupException.class, model::close);
            } finally { release.countDown(); }
            ExecutionException failure = assertThrows(ExecutionException.class, () -> result.get(3, TimeUnit.SECONDS));
            assertInstanceOf(CancellationException.class, failure.getCause());
        }
    }

    private static NativeOptions options(URI uri, Duration timeout, int requestBytes, int responseBytes, String environment) {
        return new NativeOptions(true, uri, "fixture-model", environment, true, timeout, Duration.ofSeconds(30),
                8, 24, 10000, 128, requestBytes, responseBytes, 4096, 4096, Duration.ofSeconds(2), Map.of());
    }

    private static List<NativeModel.ToolDefinition> tools() throws IOException {
        return List.of(new NativeModel.ToolDefinition("read_file", "Read a scoped file", JSON.readTree(
                "{\"type\":\"object\",\"properties\":{\"path\":{\"type\":\"string\"}},\"required\":[\"path\"],\"additionalProperties\":false}")));
    }

    private static List<NativeModel.ToolDefinition> catalog(int count) throws IOException {
        JsonNode schema = tools().getFirst().parameters();
        List<NativeModel.ToolDefinition> definitions = new ArrayList<>();
        for (int i = 0; i < count; i++) definitions.add(new NativeModel.ToolDefinition("tool_" + i, "Synthetic tool", schema));
        return List.copyOf(definitions);
    }

    private static String toolBatch(int first, int count) {
        var delta = JSON.createObjectNode();
        var calls = delta.putArray("tool_calls");
        for (int i = first; i < first + count; i++) {
            calls.addObject().put("index", i).put("id", "call_" + i).put("type", "function")
                    .putObject("function").put("name", "tool_68").put("arguments", "{\"path\":\"notes.txt\"}");
        }
        return delta.toString();
    }

    private static String textResponse(String text) throws IOException {
        return chunk(JSON.createObjectNode().put("role", "assistant").put("content", text).toString(), "stop") + usage(20, 10) + done();
    }

    private static String toolChunk(String name, String arguments, String finish) throws IOException {
        var delta = JSON.createObjectNode();
        delta.putArray("tool_calls").addObject().put("index", 0).put("id", "call_1").put("type", "function")
                .putObject("function").put("name", name).put("arguments", arguments);
        return chunk(delta.toString(), finish);
    }

    private static String chunk(String delta, String finish) {
        return "data: {\"id\":\"chat_fixture\",\"object\":\"chat.completion.chunk\",\"model\":\"fixture-model\",\"choices\":[{\"index\":0,\"delta\":"
                + delta + ",\"finish_reason\":" + (finish == null ? "null" : "\"" + finish + "\"") + "}]}\n\n";
    }

    private static String usage(int prompt, int completion) {
        return "data: {\"id\":\"chat_fixture\",\"object\":\"chat.completion.chunk\",\"model\":\"fixture-model\",\"choices\":[],\"usage\":{\"prompt_tokens\":"
                + prompt + ",\"completion_tokens\":" + completion + ",\"total_tokens\":" + (prompt + completion) + "}}\n\n";
    }

    private static String done() { return "data: [DONE]\n\n"; }

    private static void send(HttpExchange exchange, int status, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) { output.write(bytes); }
    }

    private static void await(CountDownLatch latch) {
        try { latch.await(15, TimeUnit.SECONDS); }
        catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
    }

    private static final class Fixture implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        Fixture(HttpHandler handler) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", handler); server.setExecutor(executor); server.start();
        }
        URI uri() { return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions"); }
        @Override public void close() { server.stop(0); executor.shutdownNow(); }
    }
}
