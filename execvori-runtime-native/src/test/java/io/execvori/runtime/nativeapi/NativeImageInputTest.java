package io.execvori.runtime.nativeapi;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.execvori.domain.Project;
import io.execvori.domain.RunState;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.RunImage;
import io.execvori.runtime.spi.RunRequest;
import io.execvori.runtime.spi.RuntimeCheckpoint;
import io.execvori.runtime.spi.RuntimeJournal;
import io.execvori.runtime.spi.RuntimePauseException;
import io.execvori.runtime.spi.SessionRequest;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(45)
class NativeImageInputTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PROMPT = "Review this image and inspect notes.txt.";
    @TempDir Path workspace;

    @Test void originalUserImagePartsAreCountedAndTransmittedAsExactBytes() throws Exception {
        RunImage image = image(24, 42);
        List<NativeModel.Message> messages = List.of(
                new NativeModel.Message("system", "Synthetic instructions", List.of(), null),
                new NativeModel.Message("user", PROMPT, List.of(), null),
                new NativeModel.Message("user", "Repository source", List.of(), null));
        try (Fixture fixture = new Fixture(false)) {
            NativeOptions options = options(fixture.uri(), 262144);
            int textBytes = OpenAiChatModel.requestBytes(options, messages, List.of(), 128);
            int imageBytes = OpenAiChatModel.requestBytes(options, messages, List.of(image), List.of(), 128);
            assertTrue(imageBytes > textBytes + image.byteCount());
            try (OpenAiChatModel model = new OpenAiChatModel(options)) {
                assertEquals("Reviewed.", model.streamWithImages(messages, List.of(image), List.of(), 128,
                        ignored -> {}, CancellationToken.NONE).text());
            }
            assertEquals(1, fixture.requests.size());
            assertEquals(imageBytes, fixture.sizes.getFirst());
            assertImage(fixture.requests.getFirst(), image);
            assertTrue(fixture.requests.getFirst().path("messages").get(0).path("content").isTextual());
            assertEquals("Repository source", fixture.requests.getFirst().path("messages").get(2).path("content").asText());
            assertFalse(fixture.requests.getFirst().path("store").asBoolean(true));
        }
    }

    @Test void imagesSurviveToolTurnAndCheckpointContinuationWithoutEmbeddingBytesInCheckpoint() throws Exception {
        Assumptions.assumeTrue(NativeTools.supportsWorkspace(workspace.toRealPath()));
        Files.writeString(workspace.resolve("notes.txt"), "Reviewed synthetic notes");
        RunImage image = image(24, 42);
        RunImage different = image(24, 99);
        List<RunImage> images = List.of(image);
        SessionRequest project = new SessionRequest(new Project(UUID.randomUUID(), "Image fixture", workspace.toRealPath(), Instant.now()));
        try (Fixture fixture = new Fixture(true)) {
            NativeOptions options = options(fixture.uri(), 262144);
            Journal first = new Journal("tool-call_img_read");
            try (NativeRuntime runtime = new NativeRuntime(options); var session = runtime.openSession(project)) {
                runtime.validateImages(project, PROMPT, images);
                assertThrows(RuntimePauseException.class, () -> session.executeWithImages(
                        new RunRequest(UUID.randomUUID(), PROMPT), images, event -> {}, CancellationToken.NONE,
                        (approval, token) -> true, first));
            }
            assertEquals(List.of("model-1", "tool-call_img_read"), first.begun);
            assertNotNull(first.latest);
            assertFalse(first.latest.content().contains(image.dataUrl()));
            assertFalse(first.latest.content().contains("data:image/png;base64,"));
            assertNull(first.pending);
            assertEquals(1, fixture.requests.size());

            Journal second = new Journal(null);
            try (NativeRuntime runtime = new NativeRuntime(options)) {
                assertThrows(IllegalArgumentException.class, () -> runtime.resumeSession(project, first.latest.content()));
                assertThrows(IllegalArgumentException.class, () ->
                        runtime.resumeSessionWithImages(project, first.latest.content(), List.of(different)));
                assertEquals(1, fixture.requests.size());
                try (var session = runtime.resumeSessionWithImages(project, first.latest.content(), images)) {
                    assertEquals(RunState.SUCCEEDED, session.executeWithImages(
                            new RunRequest(UUID.randomUUID(), PROMPT), images, event -> {}, CancellationToken.NONE,
                            (approval, token) -> fail("The completed tool must not request approval again"), second).state());
                }
            }
            assertEquals(List.of("model-2"), second.begun);
            assertEquals(2, fixture.requests.size());
            for (JsonNode request : fixture.requests) assertImage(request, image);
            JsonNode messages = fixture.requests.get(1).path("messages");
            assertTrue(java.util.stream.StreamSupport.stream(messages.spliterator(), false).anyMatch(message ->
                    message.path("role").asText().equals("tool") &&
                            message.path("tool_call_id").asText().equals("call_img_read") &&
                            message.path("content").asText().contains("Reviewed synthetic notes")));
            assertFalse(second.latest.content().contains(image.dataUrl()));
        }
    }

    @Test void configuredContextBudgetRejectsImageBeforeExternalRequest() throws Exception {
        Assumptions.assumeTrue(NativeTools.supportsWorkspace(workspace.toRealPath()));
        RunImage image = image(96, 17);
        SessionRequest project = new SessionRequest(new Project(UUID.randomUUID(), "Budget fixture", workspace.toRealPath(), Instant.now()));
        try (Fixture fixture = new Fixture(false);
             NativeRuntime runtime = new NativeRuntime(options(fixture.uri(), 16384))) {
            runtime.validatePrompt(project, PROMPT);
            assertThrows(IllegalArgumentException.class, () -> runtime.validateImages(project, PROMPT, List.of(image)));
            assertTrue(fixture.requests.isEmpty());
        }
    }

    private static void assertImage(JsonNode request, RunImage image) {
        var parts = request.path("messages").get(1).path("content");
        assertTrue(parts.isArray());
        assertEquals(2, parts.size());
        assertEquals("text", parts.get(0).path("type").asText());
        assertEquals(PROMPT, parts.get(0).path("text").asText());
        assertEquals("image_url", parts.get(1).path("type").asText());
        String url = parts.get(1).path("image_url").path("url").asText();
        assertEquals(image.dataUrl(), url);
        assertArrayEquals(image.bytes(), java.util.Base64.getDecoder().decode(url.substring(url.indexOf(',') + 1)));
    }

    private static RunImage image(int size, int seed) throws Exception {
        BufferedImage png = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        Random random = new Random(seed);
        for (int y = 0; y < size; y++) for (int x = 0; x < size; x++) png.setRGB(x, y, random.nextInt(1 << 24));
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(png, "png", output));
        byte[] bytes = output.toByteArray();
        return new RunImage(UUID.randomUUID(), "fixture.png", "image/png",
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)), bytes);
    }

    private static NativeOptions options(URI endpoint, int context) {
        return new NativeOptions(true, endpoint, "fixture-model", "", true,
                Duration.ofSeconds(5), Duration.ofSeconds(30), 8, 24, 10000, 128,
                1_048_576, 2_097_152, 65_536, 16_384, Duration.ofSeconds(3), Map.of(), context);
    }

    private static final class Journal implements RuntimeJournal {
        final List<String> begun = new ArrayList<>();
        final String pauseAfter;
        RuntimeCheckpoint latest;
        String pending;
        Journal(String pauseAfter) { this.pauseAfter = pauseAfter; }
        @Override public void save(RuntimeCheckpoint checkpoint) { assertNull(pending); latest = checkpoint; }
        @Override public void begin(String id, String kind, String description) {
            assertNull(pending); pending = id; begun.add(id);
        }
        @Override public void complete(String id, RuntimeCheckpoint checkpoint) {
            assertEquals(pending, id); pending = null; latest = checkpoint;
            if (id.equals(pauseAfter)) throw new RuntimePauseException("Synthetic checkpoint pause");
        }
    }

    private static final class Fixture implements AutoCloseable {
        final List<JsonNode> requests = new CopyOnWriteArrayList<>();
        final List<Integer> sizes = new CopyOnWriteArrayList<>();
        final HttpServer server;
        final java.util.concurrent.ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        Fixture(boolean toolsFirst) throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(executor);
            server.createContext("/v1/chat/completions", exchange -> {
                byte[] request = exchange.getRequestBody().readAllBytes();
                requests.add(JSON.readTree(request)); sizes.add(request.length);
                String delta = toolsFirst && requests.size() == 1
                        ? "{\"role\":\"assistant\",\"tool_calls\":[{\"index\":0,\"id\":\"call_img_read\",\"type\":\"function\",\"function\":{\"name\":\"read_file\",\"arguments\":\"{\\\"path\\\":\\\"notes.txt\\\"}\"}}]}"
                        : "{\"role\":\"assistant\",\"content\":\"Reviewed.\"}";
                String finish = toolsFirst && requests.size() == 1 ? "tool_calls" : "stop";
                String response = "data: {\"id\":\"image_fixture\",\"object\":\"chat.completion.chunk\",\"model\":\"fixture-model\",\"choices\":[{\"index\":0,\"delta\":"
                        + delta + ",\"finish_reason\":\"" + finish + "\"}]}\n\n"
                        + "data: {\"id\":\"image_fixture\",\"object\":\"chat.completion.chunk\",\"model\":\"fixture-model\",\"choices\":[],\"usage\":{\"prompt_tokens\":20,\"completion_tokens\":10,\"total_tokens\":30}}\n\n"
                        + "data: [DONE]\n\n";
                byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, bytes.length);
                try (var output = exchange.getResponseBody()) { output.write(bytes); }
            });
            server.start();
        }
        URI uri() { return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions"); }
        @Override public void close() { server.stop(0); executor.shutdownNow(); }
    }
}
