package io.execvori.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import io.execvori.control.store.ExecutionStore;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ControlApiTest {
    @TempDir
    static Path directory;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("execvori.database.path", () -> directory.resolve("api-test.db").toString());
    }

    @LocalServerPort
    int port;

    WebTestClient client;

    @BeforeEach
    void connectToActualHttpListener() {
        client = WebTestClient.bindToServer()
                .baseUrl("http://127.0.0.1:" + port)
                .responseTimeout(Duration.ofSeconds(15))
                .build();
    }

    @Autowired
    ExecutionStore store;

    @Test
    void healthAndCapabilitiesDescribeOnlyImplementedFeatures() {
        client.get().uri("/actuator/health").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("UP");
        client.get().uri("/api/v1/system").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.name").isEqualTo("EX Pilot")
                .jsonPath("$.milestone").isEqualTo("M17 implementation candidate")
                .jsonPath("$.storageMode").isEqualTo("SQLITE")
                .jsonPath("$.externalRuntimesAvailable").isEqualTo(false);
        client.get().uri("/api/v1/system/info").exchange().expectStatus().isOk()
                .expectHeader().valueEquals("Cache-Control", "no-store")
                .expectBody().jsonPath("$.product").isEqualTo("EX Pilot")
                .jsonPath("$.version").isEqualTo("0.17.0")
                .jsonPath("$.database.schemaVersion").isEqualTo(12)
                .jsonPath("$.database.compatibility").isEqualTo("CURRENT")
                .jsonPath("$.updates.mode").isEqualTo("MANUAL")
                .jsonPath("$.updates.signed").isEqualTo(false)
                .jsonPath("$.database.path").doesNotExist()
                .jsonPath("$.environment").doesNotExist();
        client.get().uri("/api/v1/runtimes").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.length()").isEqualTo(1)
                .jsonPath("$[0].id").isEqualTo("stub");
        client.get().uri("/api/v1/runtimes/status").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$[?(@.id == 'codex')].available").isEqualTo(List.of(false))
                .jsonPath("$[?(@.id == 'claude-code')].available").isEqualTo(List.of(false))
                .jsonPath("$[?(@.id == 'opencode')].available").isEqualTo(List.of(false))
                .jsonPath("$[?(@.id == 'native-api')].available").isEqualTo(List.of(false));
    }

    @Test
    void runtimeContextRequiresGrantAndDoesNotEnableDisabledExecution() throws Exception {
        Path root = Files.createDirectory(directory.resolve("context-" + UUID.randomUUID())).toRealPath();
        String id = post("/api/v1/projects", Map.of("name", "Context fixture", "workspace", root.toString()))
                .path("id").asText();
        String base = "/api/v1/projects/" + id;
        client.get().uri(base + "/runtime-context").exchange().expectStatus().isForbidden().expectBody(Void.class);
        post(base + "/execution-authorization", Map.of("workspace", root.toString(), "authorized", true));
        client.get().uri(base + "/runtime-context?runtimeId=stub").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.runtimeId").isEqualTo("stub")
                .jsonPath("$.supported").isEqualTo(false).jsonPath("$.instructions.length()").isEqualTo(0);
        client.get().uri(base + "/runtime-context").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.runtimeId").isEqualTo("native-api")
                .jsonPath("$.mcpServers.length()").isEqualTo(0)
                .jsonPath("$.skills.length()").isEqualTo(0);
        client.post().uri("/api/v1/sessions").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("projectId", id, "runtimeId", "native-api"))
                .exchange().expectStatus().isEqualTo(503).expectBody(Void.class);
        post(base + "/execution-authorization/revoke", Map.of());
        client.get().uri(base + "/runtime-context?runtimeId=stub").exchange().expectStatus().isForbidden().expectBody(Void.class);
    }

    @Test
    void worktreeInventoryRequiresAuthorizationAndCandidateProvidersCannotExecute() throws Exception {
        Path root = Files.createDirectory(directory.resolve("inventory-" + UUID.randomUUID())).toRealPath();
        Process git = new ProcessBuilder("git", "-C", root.toString(), "init").redirectErrorStream(true).start();
        assertTrue(git.waitFor(10, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(0, git.exitValue(), new String(git.getInputStream().readAllBytes()));
        String projectId = post("/api/v1/projects", Map.of("name", "Inventory fixture", "workspace", root.toString()))
                .path("id").asText();
        String base = "/api/v1/projects/" + projectId;
        client.get().uri(base + "/worktrees").exchange().expectStatus().is4xxClientError().expectBody(Void.class);
        post(base + "/execution-authorization", Map.of("workspace", root.toString(), "authorized", true));
        client.get().uri(base + "/worktrees").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.length()").isEqualTo(1)
                .jsonPath("$[0].current").isEqualTo(true);
        for (String runtime : List.of("claude-code", "opencode", "native-api")) {
            client.post().uri("/api/v1/sessions").contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(Map.of("projectId", projectId, "runtimeId", runtime))
                    .exchange().expectStatus().isEqualTo(503).expectBody(Void.class);
        }
        post(base + "/execution-authorization/revoke", Map.of());
        client.get().uri(base + "/worktrees").exchange().expectStatus().is4xxClientError().expectBody(Void.class);
    }

    @Test
    void workspaceFileReviewRequiresGrantAndRejectsUnsafeOrOversizedReads() throws Exception {
        Path root = Files.createDirectory(directory.resolve("file-review-" + UUID.randomUUID())).toRealPath();
        Files.createDirectory(root.resolve("src"));
        Files.writeString(root.resolve("src/hello.txt"), "hello 世界\n");
        Files.writeString(root.resolve(".env"), "private fixture");
        Files.createDirectory(root.resolve(".git"));
        Files.writeString(root.resolve(".git/config"), "private metadata");
        Files.write(root.resolve("binary.dat"), new byte[] {0, 1, (byte) 255});
        Files.writeString(root.resolve("large.txt"), "a".repeat(256 * 1024 + 1));
        Path outside = Files.writeString(directory.resolve("outside-" + UUID.randomUUID() + ".txt"), "not in workspace");
        String id = post("/api/v1/projects", Map.of("name", "File review fixture", "workspace", root.toString())).path("id").asText();
        String base = "/api/v1/projects/" + id;
        for (String suffix : List.of("/files", "/files/text?path=src/hello.txt", "/files/git/changes", "/files/git/diff?path=src/hello.txt"))
            client.get().uri(base + suffix).exchange().expectStatus().isForbidden().expectBody(Void.class);
        post(base + "/execution-authorization", Map.of("workspace", root.toString(), "authorized", true));
        boolean supported;
        try (var entries = Files.newDirectoryStream(root)) {
            supported = entries instanceof java.nio.file.SecureDirectoryStream<?>
                    && root.getFileSystem().supportedFileAttributeViews().contains("unix");
        }
        if (!supported) {
            client.get().uri(base + "/files").exchange().expectStatus().is4xxClientError().expectBody(Void.class);
        } else {
            Files.createSymbolicLink(root.resolve("linked.txt"), outside);
            Files.createLink(root.resolve("hard.txt"), outside);
            JsonNode listed = client.get().uri(base + "/files").exchange().expectStatus().isOk()
                    .expectHeader().valueEquals("Cache-Control", "no-store")
                    .expectBody(JsonNode.class).returnResult().getResponseBody();
            assertNotNull(listed);
            var names = new java.util.HashSet<String>();
            listed.path("entries").forEach(entry -> names.add(entry.path("name").asText()));
            assertEquals(java.util.Set.of("src", "binary.dat", "large.txt"), names);
            client.get().uri(base + "/files?path=src").exchange().expectStatus().isOk()
                    .expectBody().jsonPath("$.entries[0].name").isEqualTo("hello.txt");
            client.get().uri(base + "/files/text?path=src/hello.txt").exchange().expectStatus().isOk()
                    .expectBody().jsonPath("$.present").isEqualTo(true).jsonPath("$.content").isEqualTo("hello 世界\n");
            for (String path : List.of(".env", ".git/config", "../outside.txt", "linked.txt", "hard.txt", "binary.dat", "large.txt", "src/missing.txt"))
                client.get().uri(uriBuilder -> uriBuilder.path(base + "/files/text").queryParam("path", path).build())
                        .exchange().expectStatus().isBadRequest().expectBody(Void.class);
            assertEquals("not in workspace", Files.readString(outside));
        }
        post(base + "/execution-authorization/revoke", Map.of());
        client.get().uri(base + "/files").exchange().expectStatus().isForbidden().expectBody(Void.class);
    }

    @Test
    void operatorTextSaveRequiresMatchingRevisionAndIdleAuthorizedWorkspace() throws Exception {
        Path root = Files.createDirectory(directory.resolve("file-edit-" + UUID.randomUUID())).toRealPath();
        Path file = Files.writeString(root.resolve("source.txt"), "before\r\n");
        String id = post("/api/v1/projects", Map.of("name", "File edit fixture", "workspace", root.toString())).path("id").asText();
        String base = "/api/v1/projects/" + id;
        String endpoint = base + "/files/text?path=source.txt";
        client.post().uri(endpoint).contentType(MediaType.TEXT_PLAIN).header("If-Match", "\"" + "0".repeat(64) + "\"")
                .bodyValue("unauthorized").exchange().expectStatus().isForbidden().expectBody(Void.class);
        post(base + "/execution-authorization", Map.of("workspace", root.toString(), "authorized", true));
        try (var entries = Files.newDirectoryStream(root)) {
            if (!(entries instanceof java.nio.file.SecureDirectoryStream<?>)
                    || !root.getFileSystem().supportedFileAttributeViews().contains("unix")) {
                client.post().uri(endpoint).contentType(MediaType.TEXT_PLAIN).header("If-Match", "\"" + "0".repeat(64) + "\"")
                        .bodyValue("unsupported").exchange().expectStatus().is4xxClientError().expectBody(Void.class);
                assertEquals("before\r\n", Files.readString(file));
                return;
            }
        }
        JsonNode initial = client.get().uri(endpoint).exchange().expectStatus().isOk()
                .expectBody(JsonNode.class).returnResult().getResponseBody();
        assertNotNull(initial);
        assertTrue(initial.path("editable").asBoolean());
        String first = "\"" + initial.path("revision").asText() + "\"";
        client.post().uri(endpoint).contentType(MediaType.TEXT_PLAIN).bodyValue("no revision")
                .exchange().expectStatus().isBadRequest().expectBody(Void.class);
        String large = "abc 世界\r\n".repeat(9000); // >64 KiB JSON limit, within dedicated 256 KiB text limit.
        JsonNode saved = client.post().uri(endpoint).contentType(new MediaType("text", "plain", java.nio.charset.StandardCharsets.UTF_8))
                .header("If-Match", first).bodyValue(large).exchange().expectStatus().isOk()
                .expectBody(JsonNode.class).returnResult().getResponseBody();
        assertNotNull(saved);
        assertEquals(large, saved.path("content").asText());
        assertEquals(large, Files.readString(file));
        String latest = "\"" + saved.path("revision").asText() + "\"";
        assertTrue(!first.equals(latest));
        client.post().uri(endpoint).contentType(MediaType.TEXT_PLAIN).header("If-Match", first)
                .bodyValue("stale").exchange().expectStatus().isEqualTo(409).expectBody(Void.class);
        client.post().uri(endpoint).contentType(MediaType.TEXT_PLAIN).header("If-Match", latest)
                .bodyValue("x".repeat(256 * 1024 + 1)).exchange().expectStatus().isEqualTo(413).expectBody(Void.class);
        assertEquals(large, Files.readString(file));
        // An empty text body represents zero bytes, never deletion.
        JsonNode empty = client.post().uri(endpoint).contentType(MediaType.TEXT_PLAIN).header("If-Match", latest)
                .exchange().expectStatus().isOk().expectBody(JsonNode.class).returnResult().getResponseBody();
        assertNotNull(empty);
        assertEquals(0, empty.path("bytes").asInt());
        assertTrue(Files.isRegularFile(file));
        assertEquals("", Files.readString(file));
        String emptyRevision = "\"" + empty.path("revision").asText() + "\"";
        String session = post("/api/v1/sessions", Map.of("projectId", id, "runtimeId", "stub")).path("id").asText();
        String run = post("/api/v1/runs", Map.of("sessionId", session, "prompt", "Keep workspace occupied", "scenario", "approval"))
                .path("run").path("id").asText();
        awaitState(run, "WAITING_APPROVAL");
        client.post().uri(endpoint).contentType(MediaType.TEXT_PLAIN).header("If-Match", emptyRevision)
                .bodyValue("blocked by active task").exchange().expectStatus().isEqualTo(409).expectBody(Void.class);
        post("/api/v1/runs/" + run + "/cancel", Map.of());
        awaitState(run, "CANCELED");
        assertEquals("", Files.readString(file));
        // Cancellation may publish terminal state before the dispatcher releases ownership.
        // The remaining assertion is about authorization, not that timing boundary.
        post(base + "/execution-authorization/revoke", Map.of());
        client.post().uri(endpoint).contentType(MediaType.TEXT_PLAIN).header("If-Match", emptyRevision)
                .bodyValue("revoked").exchange().expectStatus().isForbidden().expectBody(Void.class);
        assertEquals("", Files.readString(file));
    }

    @Test
    void fileManagementRequiresAuthorizationAndExactReviewedOperation() throws Exception {
        Path root = Files.createDirectory(directory.resolve("file-manage-" + UUID.randomUUID())).toRealPath();
        String id = post("/api/v1/projects", Map.of("name", "File operation fixture", "workspace", root.toString())).path("id").asText();
        String base = "/api/v1/projects/" + id;
        String endpoint = base + "/files/entries";
        Map<String, String> unapproved = Map.of("operation", "create", "directory", ".", "directoryRevision", "0".repeat(64), "name", "new.txt");
        client.post().uri(endpoint).contentType(MediaType.APPLICATION_JSON).bodyValue(unapproved)
                .exchange().expectStatus().isForbidden().expectBody(Void.class);
        post(base + "/execution-authorization", Map.of("workspace", root.toString(), "authorized", true));
        try (var entries = Files.newDirectoryStream(root)) {
            if (!(entries instanceof java.nio.file.SecureDirectoryStream<?>) ||
                    !root.getFileSystem().supportedFileAttributeViews().contains("unix")) {
                client.post().uri(endpoint).contentType(MediaType.APPLICATION_JSON).bodyValue(unapproved)
                        .exchange().expectStatus().is4xxClientError().expectBody(Void.class);
                assertTrue(Files.notExists(root.resolve("new.txt")));
                return;
            }
        }
        String revision = client.get().uri(base + "/files").exchange().expectStatus().isOk()
                .expectBody(JsonNode.class).returnResult().getResponseBody().path("revision").asText();
        Map<String, String> create = Map.of("operation", "create", "directory", ".", "directoryRevision", revision, "name", "new.txt");
        assertEquals("new.txt", post(endpoint, create).path("path").asText());
        Files.writeString(root.resolve("new.txt"), "original");
        String current = client.get().uri(base + "/files").exchange().expectStatus().isOk()
                .expectBody(JsonNode.class).returnResult().getResponseBody().path("revision").asText();
        client.post().uri(endpoint).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("operation", "create", "directory", ".", "directoryRevision", current, "name", "new.txt"))
                .exchange().expectStatus().isEqualTo(409).expectBody(Void.class);
        String textRevision = client.get().uri(base + "/files/text?path=new.txt").exchange().expectStatus().isOk()
                .expectBody(JsonNode.class).returnResult().getResponseBody().path("revision").asText();
        assertEquals("copy.txt", post(endpoint, Map.of("operation", "copy", "directory", ".", "directoryRevision", current,
                "name", "copy.txt", "source", "new.txt", "sourceRevision", textRevision)).path("path").asText());
        assertEquals("original", Files.readString(root.resolve("copy.txt")));
        client.post().uri(endpoint).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("operation", "delete-file", "path", "new.txt", "revision", textRevision, "confirmation", "copy.txt"))
                .exchange().expectStatus().isBadRequest().expectBody(Void.class);
        String session = post("/api/v1/sessions", Map.of("projectId", id, "runtimeId", "stub")).path("id").asText();
        String run = post("/api/v1/runs", Map.of("sessionId", session, "prompt", "Hold work", "scenario", "approval"))
                .path("run").path("id").asText();
        awaitState(run, "WAITING_APPROVAL");
        client.post().uri(endpoint).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("operation", "delete-file", "path", "new.txt", "revision", textRevision, "confirmation", "new.txt"))
                .exchange().expectStatus().isEqualTo(409).expectBody(Void.class);
        assertEquals("original", Files.readString(root.resolve("new.txt")));
        post("/api/v1/runs/" + run + "/cancel", Map.of());
        awaitState(run, "CANCELED");
        post(base + "/execution-authorization/revoke", Map.of());
        client.post().uri(endpoint).contentType(MediaType.APPLICATION_JSON).bodyValue(create)
                .exchange().expectStatus().isForbidden().expectBody(Void.class);
    }

    @Test
    void reviewedIndexApiRequiresAuthorizationAndCurrentReviewRevision() throws Exception {
        Path root = Files.createDirectory(directory.resolve("index-review-" + UUID.randomUUID())).toRealPath();
        String id = post("/api/v1/projects", Map.of("name", "Index review fixture", "workspace", root.toString())).path("id").asText();
        String base = "/api/v1/projects/" + id;
        String endpoint = base + "/files/git/index";
        var rejected = Map.of("operation", "stage", "path", "new.txt", "reviewRevision", "0".repeat(64));
        client.post().uri(endpoint).contentType(MediaType.APPLICATION_JSON).bodyValue(rejected)
                .exchange().expectStatus().isForbidden().expectBody(Void.class);
        post(base + "/execution-authorization", Map.of("workspace", root.toString(), "authorized", true));
        try (var entries = Files.newDirectoryStream(root)) {
            if (!(entries instanceof java.nio.file.SecureDirectoryStream<?>)
                    || !root.getFileSystem().supportedFileAttributeViews().contains("unix")) {
                client.post().uri(endpoint).contentType(MediaType.APPLICATION_JSON).bodyValue(rejected)
                        .exchange().expectStatus().is4xxClientError().expectBody(Void.class);
                return;
            }
        }
        Process git = new ProcessBuilder("git", "-C", root.toString(), "init", "-b", "main")
                .redirectErrorStream(true).start();
        assertTrue(git.waitFor(10, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(0, git.exitValue(), new String(git.getInputStream().readAllBytes()));
        Files.writeString(root.resolve("new.txt"), "original\n");
        String diff = base + "/files/git/diff?path=new.txt";
        String revision = client.get().uri(diff).exchange().expectStatus().isOk()
                .expectBody(JsonNode.class).returnResult().getResponseBody().path("reviewRevision").asText();
        Files.writeString(root.resolve("new.txt"), "changed\n");
        client.post().uri(endpoint).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("operation", "stage", "path", "new.txt", "reviewRevision", revision))
                .exchange().expectStatus().isEqualTo(409).expectBody(Void.class);
        String current = client.get().uri(diff).exchange().expectStatus().isOk()
                .expectBody(JsonNode.class).returnResult().getResponseBody().path("reviewRevision").asText();
        client.post().uri(endpoint).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("operation", "stage", "path", ".env", "reviewRevision", current))
                .exchange().expectStatus().isBadRequest().expectBody(Void.class);
        String session = post("/api/v1/sessions", Map.of("projectId", id, "runtimeId", "stub")).path("id").asText();
        String run = post("/api/v1/runs", Map.of("sessionId", session, "prompt", "Hold index workspace", "scenario", "approval"))
                .path("run").path("id").asText();
        awaitState(run, "WAITING_APPROVAL");
        client.post().uri(endpoint).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("operation", "stage", "path", "new.txt", "reviewRevision", current))
                .exchange().expectStatus().isEqualTo(409).expectBody(Void.class);
        assertEquals("changed\n", Files.readString(root.resolve("new.txt")));
        assertTrue(Files.notExists(root.resolve(".git/index")));
        post("/api/v1/runs/" + run + "/cancel", Map.of());
        awaitState(run, "CANCELED");
        post(base + "/execution-authorization/revoke", Map.of());
        client.post().uri(endpoint).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("operation", "stage", "path", "new.txt", "reviewRevision", current))
                .exchange().expectStatus().isForbidden().expectBody(Void.class);
    }

    @Test
    void demoReturnsTypedEventsAndTerminalStateWithoutProviderCredentials() {
        client.post().uri("/api/v1/demo/run").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"prompt\":\"Verify M0\"}").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.runtimeId").isEqualTo("stub")
                .jsonPath("$.run.state").isEqualTo("SUCCEEDED")
                .jsonPath("$.events[0].sequence").isEqualTo(1)
                .jsonPath("$.events[0].schemaVersion").isEqualTo(1)
                .jsonPath("$.events[0].type").isEqualTo("STATE_CHANGED")
                .jsonPath("$.events[1].type").isEqualTo("TEXT_DELTA")
                .jsonPath("$.events[1].payload.text").isNotEmpty();
    }

    @Test
    void malformedAndNonStringPromptsAreClientErrors() {
        for (String body : new String[] {"{}", "{\"prompt\":\" \"}", "{\"prompt\":123}", "{\"prompt\":true}", "{broken"}) {
            client.post().uri("/api/v1/demo/run").contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(body).exchange().expectStatus().isBadRequest()
                    .expectBody().jsonPath("$.code").isNotEmpty();
        }
        client.post().uri("/api/v1/demo/run").contentType(MediaType.TEXT_PLAIN)
                .bodyValue("hello").exchange().expectStatus().isEqualTo(415)
                .expectBody().jsonPath("$.code").isEqualTo("UNSUPPORTED_MEDIA_TYPE");
    }

    @Test
    void perRequestResourceBoundsAreEnforced() {
        client.post().uri("/api/v1/demo/run").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"prompt\":\"" + "x".repeat(16_385) + "\"}")
                .exchange().expectStatus().isBadRequest().expectBody(Void.class);
        client.post().uri("/api/v1/demo/run").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"prompt\":\"" + "x".repeat(70_000) + "\"}")
                .exchange().expectStatus().isEqualTo(413)
                .expectBody().jsonPath("$.code").isEqualTo("REQUEST_TOO_LARGE");
    }

    @Test
    void browserOriginWritesAreForbiddenAndNoCorsIsGranted() {
        for (String origin : new String[] {"https://untrusted.example", "null", "http://127.0.0.1:7820"}) {
            client.post().uri("/api/v1/demo/run").header("Origin", origin)
                    .contentType(MediaType.APPLICATION_JSON).bodyValue("{\"prompt\":\"Verify M0\"}")
                    .exchange().expectStatus().isForbidden()
                    .expectHeader().doesNotExist("Access-Control-Allow-Origin")
                    .expectBody().jsonPath("$.code").isEqualTo("BROWSER_ORIGIN_FORBIDDEN");
        }
    }

    @Test
    void browserCapabilityRequiresMatchingOriginHostAndFetchMetadata() {
        String host = "127.0.0.1:" + port;
        String origin = "http://" + host;
        String route = "/api/v1/browser/session";
        client.get().uri(route).header("Host", host).exchange().expectStatus().isForbidden().expectBody(Void.class);
        client.get().uri(route).header("Host", host).header("Sec-Fetch-Site", "cross-site")
                .header("X-Execvori-Browser", "1").exchange().expectStatus().isForbidden().expectBody(Void.class);
        client.get().uri("/api/v1/projects").header("Host", "rebind.invalid:" + port)
                .exchange().expectStatus().isForbidden().expectBody().jsonPath("$.code").isEqualTo("LOCAL_HOST_REQUIRED");
        client.get().uri("/api/v1/projects").header("Host", host).header("Origin", "https://untrusted.example")
                .exchange().expectStatus().isForbidden().expectHeader().doesNotExist("Access-Control-Allow-Origin").expectBody(Void.class);
        JsonNode session = client.get().uri(route).header("Host", host).header("Sec-Fetch-Site", "same-origin")
                .header("X-Execvori-Browser", "1").exchange().expectStatus().isOk()
                .expectHeader().valueEquals("Cache-Control", "no-store")
                .expectHeader().valueEquals("X-Frame-Options", "DENY")
                .expectBody(JsonNode.class).returnResult().getResponseBody();
        assertNotNull(session);
        String token = session.path("token").asText();
        assertEquals(43, token.length());
        for (String badToken : List.of("wrong", token + "x")) {
            client.post().uri("/api/v1/demo/run").header("Host", host).header("Origin", origin)
                    .header("Sec-Fetch-Site", "same-origin").header("X-Execvori-Browser", "1")
                    .header("X-Execvori-Token", badToken).contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(Map.of("prompt", "Browser fixture")).exchange().expectStatus().isForbidden().expectBody(Void.class);
        }
        client.post().uri("/api/v1/demo/run").header("Host", host).header("Origin", "https://untrusted.example")
                .header("Sec-Fetch-Site", "cross-site").header("X-Execvori-Browser", "1")
                .header("X-Execvori-Token", token).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("prompt", "Browser fixture")).exchange().expectStatus().isForbidden().expectBody(Void.class);
        client.post().uri("/api/v1/demo/run").header("Host", host)
                .header("Sec-Fetch-Site", "same-origin").header("X-Execvori-Browser", "1")
                .header("X-Execvori-Token", token).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("prompt", "Browser fixture")).exchange().expectStatus().isForbidden().expectBody(Void.class);
        client.post().uri("/api/v1/demo/run").header("Host", host).header("Origin", origin)
                .header("Sec-Fetch-Site", "same-origin").header("X-Execvori-Browser", "1")
                .header("X-Execvori-Token", token).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("prompt", "Browser fixture")).exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.run.state").isEqualTo("SUCCEEDED");
    }

    @Test
    void unknownApiAndUnexposedManagementEndpointsRemainUnavailable() {
        client.get().uri("/api/v1/unimplemented-features").exchange().expectStatus().isNotFound().expectBody(Void.class);
        client.get().uri("/actuator/env").exchange().expectStatus().isNotFound().expectBody(Void.class);
        client.get().uri("/api/v1/workers/gateway").exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.enabled").isEqualTo(false).jsonPath("$.listening").isEqualTo(false);
    }

    @Test
    void durableRunCanBeReadAndReplayedFromLastEventId() throws Exception {
        String session = createSession();
        JsonNode started = post("/api/v1/runs", Map.of("sessionId", session, "prompt", "M1 test fixture"));
        String run = started.path("run").path("id").asText();
        awaitState(run, "SUCCEEDED");
        JsonNode page = client.get().uri("/api/v1/runs/" + run + "/events?after=0&limit=100")
                .exchange().expectStatus().isOk().expectBody(JsonNode.class).returnResult().getResponseBody();
        assertNotNull(page);
        assertTrue(page.path("terminal").asBoolean());
        long lastSequence = page.path("lastSequence").asLong();
        List<ServerSentEvent<JsonNode>> replay = client.get()
                .uri("/api/v1/runs/" + run + "/events/stream?after=0")
                .header("Last-Event-ID", "1").accept(MediaType.TEXT_EVENT_STREAM)
                .exchange().expectStatus().isOk()
                .returnResult(new ParameterizedTypeReference<ServerSentEvent<JsonNode>>() {})
                .getResponseBody().collectList().block(Duration.ofSeconds(10));
        assertNotNull(replay);
        assertTrue(!replay.isEmpty());
        for (int index = 0; index < replay.size(); index++) {
            assertEquals(Long.toString(index + 2L), replay.get(index).id());
            assertEquals(replay.get(index).event(), replay.get(index).data().path("type").asText());
        }
        assertEquals(Long.toString(lastSequence), replay.getLast().id());
        assertEquals("RUN_FINISHED", replay.getLast().event());
        client.get().uri("/api/v1/runs/" + UUID.randomUUID()).exchange().expectStatus().isNotFound()
                .expectBody().jsonPath("$.code").isEqualTo("NOT_FOUND");
        client.get().uri("/api/v1/runs/not-a-uuid").exchange().expectStatus().isBadRequest()
                .expectBody().jsonPath("$.code").exists();
        client.get().uri("/api/v1/runs/" + run + "/events/stream")
                .header("Last-Event-ID", "invalid").exchange().expectStatus().isBadRequest()
                .expectBody().jsonPath("$.code").isEqualTo("INVALID_ARGUMENT");
    }

    @Test
    void durableApprovalArtifactsAndCancellationRespectCurrentState() throws Exception {
        String session = createSession();
        String approvalRun = post("/api/v1/runs", Map.of("sessionId", session,
                "prompt", "Approval fixture", "scenario", "approval")).path("run").path("id").asText();
        awaitState(approvalRun, "WAITING_APPROVAL");
        JsonNode approvals = client.get().uri("/api/v1/runs/" + approvalRun + "/approvals")
                .exchange().expectStatus().isOk().expectBody(JsonNode.class).returnResult().getResponseBody();
        assertNotNull(approvals);
        String approval = approvals.get(0).path("id").asText();
        client.post().uri("/api/v1/approvals/" + approval + "/decision").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("approved", "true")).exchange().expectStatus().isBadRequest().expectBody(Void.class);
        post("/api/v1/approvals/" + approval + "/decision", Map.of("approved", true));
        awaitState(approvalRun, "SUCCEEDED");
        client.post().uri("/api/v1/approvals/" + approval + "/decision").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("approved", false)).exchange().expectStatus().isEqualTo(409)
                .expectBody().jsonPath("$.code").isEqualTo("CONFLICT");

        String waiting = post("/api/v1/runs", Map.of("sessionId", session,
                "prompt", "Cancellation fixture", "scenario", "wait")).path("run").path("id").asText();
        awaitState(waiting, "RUNNING");
        awaitEvent(waiting, "TEXT_DELTA");
        UUID artifact = UUID.randomUUID();
        String artifactContent = "HTTP artifact fixture — 中文\n<script>treated as text</script>\n";
        store.append(UUID.fromString(waiting), artifact, "api-test", EventType.ARTIFACT,
                new EventPayload.Artifact("test-output.txt", "text/plain", artifactContent, false, "API_TEST_FIXTURE"),
                RunState.RUNNING, RunState.RUNNING, Instant.now());
        client.get().uri("/api/v1/runs/" + waiting + "/artifacts").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$[0].id").isEqualTo(artifact.toString())
                .jsonPath("$[0].provenance").isEqualTo("API_TEST_FIXTURE");
        client.get().uri("/api/v1/runs/" + waiting + "/artifacts/" + artifact + "/content")
                .accept(MediaType.TEXT_PLAIN).exchange().expectStatus().isOk()
                .expectHeader().contentType("text/plain;charset=UTF-8")
                .expectHeader().valueEquals("X-Content-Type-Options", "nosniff")
                .expectBody(String.class).isEqualTo(artifactContent);
        client.get().uri("/api/v1/runs/" + approvalRun + "/artifacts/" + artifact + "/content")
                .accept(MediaType.TEXT_PLAIN).exchange().expectStatus().isNotFound()
                .expectHeader().contentType(MediaType.APPLICATION_JSON)
                .expectBody().jsonPath("$.code").isEqualTo("NOT_FOUND");
        JsonNode queued = post("/api/v1/runs", Map.of("sessionId", session, "prompt", "Queued same-session fixture"));
        String queuedId = queued.path("run").path("id").asText();
        client.get().uri("/api/v1/runs/" + queuedId).exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.run.state").isEqualTo("QUEUED");
        post("/api/v1/runs/" + waiting + "/cancel", Map.of());
        awaitState(waiting, "CANCELED");
        awaitState(queuedId, "SUCCEEDED");
    }

    @Test
    void workspaceAuthorizationRequiresExplicitMatchingPathAndCanBeRevoked() throws Exception {
        Path workspace = Files.createDirectory(directory.resolve("authorization-" + UUID.randomUUID())).toRealPath();
        JsonNode project = post("/api/v1/projects", Map.of("name", "Authorization fixture", "workspace", workspace.toString()));
        String projectId = project.path("id").asText();
        String authorization = "/api/v1/projects/" + projectId + "/execution-authorization";
        client.get().uri(authorization).exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.authorized").isEqualTo(false);
        client.post().uri(authorization).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("workspace", directory.toRealPath().toString(), "authorized", true))
                .exchange().expectStatus().is4xxClientError().expectBody(Void.class);
        client.get().uri(authorization).exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.authorized").isEqualTo(false);
        client.post().uri(authorization).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("workspace", workspace.toString(), "authorized", "true"))
                .exchange().expectStatus().isBadRequest().expectBody(Void.class);
        assertTrue(post(authorization, Map.of("workspace", workspace.toString(), "authorized", true))
                .path("authorized").asBoolean());
        client.post().uri("/api/v1/sessions").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("projectId", projectId, "runtimeId", "codex"))
                .exchange().expectStatus().isEqualTo(503)
                .expectBody().jsonPath("$.code").isEqualTo("RUNTIME_UNAVAILABLE");
        assertEquals(false, post(authorization + "/revoke", Map.of()).path("authorized").asBoolean());
        client.get().uri(authorization).exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.authorized").isEqualTo(false);
    }

    @Test
    void retainedWorkspaceGuardRequiresPausedRunAndExplicitStopConfirmation() throws Exception {
        Path workspace = Files.createDirectory(directory.resolve("guard-" + UUID.randomUUID())).toRealPath();
        String project = post("/api/v1/projects", Map.of("name", "Retained guard fixture", "workspace", workspace.toString()))
                .path("id").asText();
        String guardPath = "/api/v1/projects/" + project + "/execution-guard";
        client.get().uri(guardPath).exchange().expectStatus().isOk().expectBody(String.class).isEqualTo("null");
        String session = post("/api/v1/sessions", Map.of("projectId", project)).path("id").asText();
        post("/api/v1/projects/" + project + "/execution-authorization",
                Map.of("workspace", workspace.toString(), "authorized", true));
        UUID runId = UUID.randomUUID();
        // Seed a committed provider claim without dispatching any real process.
        synchronized (store) {
            store.createRun(new ManagedRun(Run.queued(runId, UUID.fromString(session), Instant.now()),
                    "Recovered execution fixture", "normal", null));
            store.claimRun(runId, workspace.toString(), Instant.now());
        }
        client.get().uri(guardPath).exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.runId").isEqualTo(runId.toString())
                .jsonPath("$.workspace").isEqualTo(workspace.toString());
        client.post().uri(guardPath + "/reconcile").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("runId", runId.toString(), "confirmedStopped", true))
                .exchange().expectStatus().isEqualTo(409)
                .expectBody().jsonPath("$.code").isEqualTo("CONFLICT");
        store.pauseRun(runId, "Provider cleanup requires operator verification.", Instant.now());
        for (Map<String, ?> invalid : List.<Map<String, ?>>of(Map.of("runId", runId.toString()),
                Map.of("runId", runId.toString(), "confirmedStopped", false),
                Map.of("runId", runId.toString(), "confirmedStopped", "true"),
                Map.of("runId", "invalid", "confirmedStopped", true))) {
            client.post().uri(guardPath + "/reconcile").contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(invalid).exchange().expectStatus().isBadRequest().expectBody(Void.class);
        }
        client.get().uri(guardPath).exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.runId").isEqualTo(runId.toString());
        JsonNode receipt = post(guardPath + "/reconcile", Map.of("runId", runId.toString(), "confirmedStopped", true));
        assertEquals(runId.toString(), receipt.path("runId").asText());
        assertEquals(project, receipt.path("projectId").asText());
        client.get().uri(guardPath).exchange().expectStatus().isOk().expectBody(String.class).isEqualTo("null");
    }

    private String createSession() throws Exception {
        Path workspace = Files.createDirectory(directory.resolve("workspace-" + UUID.randomUUID()));
        JsonNode project = post("/api/v1/projects", Map.of("name", "HTTP fixture", "workspace", workspace.toString()));
        assertEquals(workspace.toString(), project.path("workspace").asText());
        return post("/api/v1/sessions", Map.of("projectId", project.path("id").asText()))
                .path("id").asText();
    }

    private JsonNode post(String path, Map<String, ?> body) {
        JsonNode result = client.post().uri(path).contentType(MediaType.APPLICATION_JSON).bodyValue(body)
                .exchange().expectStatus().isOk().expectBody(JsonNode.class).returnResult().getResponseBody();
        assertNotNull(result);
        return result;
    }

    private void awaitState(String run, String expected) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        String actual = "";
        while (System.nanoTime() < deadline) {
            JsonNode current = client.get().uri("/api/v1/runs/" + run).exchange().expectStatus().isOk()
                    .expectBody(JsonNode.class).returnResult().getResponseBody();
            assertNotNull(current);
            actual = current.path("run").path("state").asText();
            if (actual.equals(expected)) {
                return;
            }
            Thread.sleep(25);
        }
        assertEquals(expected, actual, "Run did not reach the expected state");
    }

    private void awaitEvent(String run, String expected) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            JsonNode page = client.get().uri("/api/v1/runs/" + run + "/events").exchange().expectStatus().isOk()
                    .expectBody(JsonNode.class).returnResult().getResponseBody();
            assertNotNull(page);
            for (JsonNode event : page.path("events")) {
                if (expected.equals(event.path("type").asText())) {
                    return;
                }
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Run did not emit " + expected);
    }
}
