package io.execvori.server;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class TeamApiTest {
    @TempDir static Path directory;
    @LocalServerPort int port;
    WebTestClient client;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("execvori.database.path", () -> directory.resolve("teams-api.sqlite").toString());
    }

    @BeforeEach
    void connect() {
        client = WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port)
                .responseTimeout(Duration.ofSeconds(15)).build();
    }

    @Test
    void strictPolicyParsingAndBrowserCapabilityPreventUnreviewedChanges() {
        int before = get("/api/v1/teams").size();
        var policy = Map.of("allowedRuntimeIds", List.of("stub"), "maxActiveRuns", 0,
                "remoteOperatorAllowed", "true", "maxSessionSeconds", 3600);
        client.post().uri("/api/v1/teams").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("name", "No coercion", "policy", policy)).exchange()
                .expectStatus().isBadRequest().expectBody().jsonPath("$.code").isEqualTo("INVALID_ARGUMENT");
        client.post().uri("/api/v1/teams").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("name", "No hidden tenant authority", "policy", policy(), "remoteAdmin", true))
                .exchange().expectStatus().isBadRequest().expectBody().jsonPath("$.code").isEqualTo("INVALID_ARGUMENT");
        client.post().uri("/api/v1/teams").contentType(MediaType.APPLICATION_JSON)
                .header("Origin", "http://127.0.0.1:" + port).header("Sec-Fetch-Site", "same-origin")
                .bodyValue(Map.of("name", "Missing browser capability", "policy", policy()))
                .exchange().expectStatus().isForbidden().expectBody(Void.class);
        assertEquals(before, get("/api/v1/teams").size());
    }

    @Test
    void stalePolicyRevisionCannotOverwriteAnAcceptedChange() {
        JsonNode team = post("/api/v1/teams", Map.of("name", "CAS team", "policy", policy()));
        String base = "/api/v1/teams/" + team.get("id").asText();
        var update = Map.of("expectedRevision", team.get("revision").asLong(), "name", "Reviewed policy",
                "status", "ACTIVE", "policy", policy());
        JsonNode result = post(base + "/policy", update);
        long revision = result.get("team").get("revision").asLong();
        client.post().uri(base + "/policy").contentType(MediaType.APPLICATION_JSON).bodyValue(update)
                .exchange().expectStatus().isEqualTo(409).expectBody().jsonPath("$.code").isEqualTo("CONFLICT");
        assertEquals(revision, get(base).get("revision").asLong());
        client.get().uri(base + "/usage?from=not-an-instant&to=2026-12-03T00:00:00Z")
                .exchange().expectStatus().isBadRequest().expectBody().jsonPath("$.code").isEqualTo("INVALID_ARGUMENT");
        client.get().uri(base + "/usage?from=2026-12-03T00:00:00Z&to=2026-12-02T00:00:00Z")
                .exchange().expectStatus().isBadRequest().expectBody().jsonPath("$.code").isEqualTo("INVALID_ARGUMENT");
    }

    @Test
    void teamMemberRouteCannotMintAnInvitationUnderAnotherTeam() throws Exception {
        JsonNode team = post("/api/v1/teams", Map.of("name", "Scoped team", "policy", policy()));
        String base = "/api/v1/teams/" + team.get("id").asText();
        Path workspace = Files.createDirectory(directory.resolve("project-" + UUID.randomUUID())).toRealPath();
        JsonNode project = post("/api/v1/projects", Map.of("name", "Scoped project", "workspace", workspace.toString()));
        JsonNode assigned = post(base + "/projects", Map.of("projectId", project.get("id").asText(),
                "expectedRevision", team.get("revision").asLong()));
        JsonNode member = post(base + "/members", Map.of("name", "Read-only member", "role", "VIEWER",
                "projectIds", List.of(project.get("id").asText()),
                "expectedRevision", assigned.get("team").get("revision").asLong()));
        JsonNode other = post("/api/v1/teams", Map.of("name", "Other team", "policy", policy()));
        var invitation = Map.of("name", "Scoped device", "ttlSeconds", 600, "sessionSeconds", 3600);
        int before = get("/api/v1/access/invitations").size();
        client.post().uri("/api/v1/teams/" + other.get("id").asText() + "/members/" + member.get("id").asText() + "/invitations")
                .contentType(MediaType.APPLICATION_JSON).bodyValue(invitation).exchange().expectStatus().isNotFound()
                .expectBody().jsonPath("$.code").isEqualTo("NOT_FOUND");
        assertEquals(before, get("/api/v1/access/invitations").size());
        JsonNode created = post(base + "/members/" + member.get("id").asText() + "/invitations", invitation);
        assertEquals("VIEWER", created.get("role").asText());
        assertEquals(project.get("id").asText(), created.get("projectIds").get(0).asText());
        assertEquals(1, created.get("projectIds").size());
    }

    private static Map<String, Object> policy() {
        return Map.of("allowedRuntimeIds", List.of("stub"), "maxActiveRuns", 0,
                "remoteOperatorAllowed", false, "maxSessionSeconds", 3600);
    }

    private JsonNode post(String path, Object body) {
        return client.post().uri(path).contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange()
                .expectStatus().isOk().expectBody(JsonNode.class).returnResult().getResponseBody();
    }

    private JsonNode get(String path) {
        return client.get().uri(path).exchange().expectStatus().isOk().expectBody(JsonNode.class).returnResult().getResponseBody();
    }
}
