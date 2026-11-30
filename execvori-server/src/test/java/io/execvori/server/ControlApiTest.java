package io.execvori.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.reactive.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ControlApiTest {
    @TempDir
    static Path directory;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("execvori.database.path", () -> directory.resolve("api-test.db").toString());
    }

    @Autowired
    WebTestClient client;

    @Test
    void healthAndCapabilitiesDescribeOnlyImplementedFeatures() {
        client.get().uri("/actuator/health").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("UP");
        client.get().uri("/api/v1/system").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.name").isEqualTo("Execvori EX")
                .jsonPath("$.milestone").isEqualTo("M1")
                .jsonPath("$.storageMode").isEqualTo("SQLITE")
                .jsonPath("$.externalRuntimesAvailable").isEqualTo(false);
        client.get().uri("/api/v1/runtimes").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.length()").isEqualTo(1)
                .jsonPath("$[0].id").isEqualTo("stub");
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
                .exchange().expectStatus().isBadRequest();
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
    void unknownApiAndUnexposedManagementEndpointsRemainUnavailable() {
        client.get().uri("/api/v1/workers").exchange().expectStatus().isNotFound();
        client.get().uri("/actuator/env").exchange().expectStatus().isNotFound();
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
        client.get().uri("/api/v1/runs/not-a-uuid").exchange().expectStatus().isBadRequest();
        client.get().uri("/api/v1/runs/" + run + "/events/stream")
                .header("Last-Event-ID", "invalid").exchange().expectStatus().isBadRequest();
    }

    @Test
    void durableApprovalAndCancellationRespectCurrentState() throws Exception {
        String session = createSession();
        String approvalRun = post("/api/v1/runs", Map.of("sessionId", session,
                "prompt", "Approval fixture", "scenario", "approval")).path("run").path("id").asText();
        awaitState(approvalRun, "WAITING_APPROVAL");
        JsonNode approvals = client.get().uri("/api/v1/runs/" + approvalRun + "/approvals")
                .exchange().expectStatus().isOk().expectBody(JsonNode.class).returnResult().getResponseBody();
        assertNotNull(approvals);
        String approval = approvals.get(0).path("id").asText();
        client.post().uri("/api/v1/approvals/" + approval + "/decision").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("approved", "true")).exchange().expectStatus().isBadRequest();
        post("/api/v1/approvals/" + approval + "/decision", Map.of("approved", true));
        awaitState(approvalRun, "SUCCEEDED");
        client.post().uri("/api/v1/approvals/" + approval + "/decision").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("approved", false)).exchange().expectStatus().isEqualTo(409)
                .expectBody().jsonPath("$.code").isEqualTo("CONFLICT");

        String waiting = post("/api/v1/runs", Map.of("sessionId", session,
                "prompt", "Cancellation fixture", "scenario", "wait")).path("run").path("id").asText();
        awaitState(waiting, "RUNNING");
        JsonNode queued = post("/api/v1/runs", Map.of("sessionId", session, "prompt", "Queued same-session fixture"));
        String queuedId = queued.path("run").path("id").asText();
        client.get().uri("/api/v1/runs/" + queuedId).exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.run.state").isEqualTo("QUEUED");
        post("/api/v1/runs/" + waiting + "/cancel", Map.of());
        awaitState(waiting, "CANCELED");
        awaitState(queuedId, "SUCCEEDED");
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
}
