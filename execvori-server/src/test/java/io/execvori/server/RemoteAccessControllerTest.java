package io.execvori.server;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.execvori.control.ExecutionService;
import io.execvori.control.access.RemoteAccessService;
import java.nio.file.Path;
import java.time.Duration;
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
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RemoteAccessControllerTest {
    @TempDir static Path directory;
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        registry.add("execvori.database.path", () -> directory.resolve("access-api.db").toString());
    }
    @LocalServerPort int port;
    @Autowired ExecutionService executions;
    @Autowired RemoteAccessService access;
    WebTestClient client;
    @BeforeEach void connect() {
        client = WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port).responseTimeout(Duration.ofSeconds(10)).build();
    }

    @Test void localModeAdministrationKeepsTokensOutOfListsAndRevokesConsumedDevices() throws Exception {
        client.get().uri("/api/v1/access/session").exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.mode").isEqualTo("local").jsonPath("$.csrfToken").doesNotExist();
        client.get().uri("/api/v1/access/gateway").exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.enabled").isEqualTo(false).jsonPath("$.listening").isEqualTo(false);
        UUID project = executions.createProject("Local grant", directory.toString()).id();
        JsonNode invitation = post("/api/v1/access/invitations", Map.of("name", "Test browser", "role", "OPERATOR",
                "projectIds", List.of(project), "ttlSeconds", 300, "sessionSeconds", 3600));
        String token = invitation.path("token").asText();
        assertTrue(token.matches("[A-Za-z0-9_-]{43}"));
        byte[] listed = client.get().uri("/api/v1/access/invitations").exchange().expectStatus().isOk().expectBody().returnResult().getResponseBody();
        assertNotNull(listed);
        assertFalse(new String(listed, java.nio.charset.StandardCharsets.UTF_8).contains(token));
        var device = access.pair(token);
        JsonNode revoked = post("/api/v1/access/devices/" + device.device().id() + "/revoke", Map.of());
        assertTrue(revoked.path("revokedAt").isTextual());
        assertThrows(io.execvori.control.access.RemoteAccessException.class, () -> access.authenticate(device.credential()));
        client.get().uri("/api/v1/access/audit").exchange().expectStatus().isOk().expectBody()
                .jsonPath("$[?(@.action == 'DEVICE_REVOKED')].outcome").isEqualTo(List.of("SUCCEEDED"));
    }

    @Test void localInvitationInputIsStrictAndKeepsExistingBrowserCapabilityBoundary() {
        for (String body : List.of("{\"name\":\"a\",\"name\":\"b\"}", "{\"name\":1}", "{} {}", "[]")) {
            client.post().uri("/api/v1/access/invitations").contentType(MediaType.APPLICATION_JSON).bodyValue(body)
                    .exchange().expectStatus().isBadRequest().expectBody(Void.class);
        }
        client.post().uri("/api/v1/access/invitations").header("Origin", "https://other.invalid")
                .header("Sec-Fetch-Site", "cross-site").contentType(MediaType.APPLICATION_JSON).bodyValue("{}")
                .exchange().expectStatus().isForbidden().expectBody(Void.class);
        client.post().uri("/api/v1/access/invitations").header("Origin", "http://127.0.0.1:" + port)
                .header("Sec-Fetch-Site", "same-origin").header("X-Execvori-Browser", "1")
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{}")
                .exchange().expectStatus().isForbidden().expectBody(Void.class);
        client.get().uri("/api/v1/access/devices?limit=0").exchange().expectStatus().isBadRequest().expectBody(Void.class);
        client.get().uri("/api/v1/access/audit?offset=-1").exchange().expectStatus().isBadRequest().expectBody(Void.class);
    }

    @Test void invitationRevocationIsLocalAndPairingIsNotAvailableOnTheLoopbackApi() throws Exception {
        UUID project = executions.createProject("Invitation revoke", directory.toString()).id();
        JsonNode invitation = post("/api/v1/access/invitations", Map.of("name", "Unused browser", "role", "VIEWER",
                "projectIds", List.of(project), "ttlSeconds", 300, "sessionSeconds", 60));
        JsonNode revoked = post("/api/v1/access/invitations/" + invitation.path("id").asText() + "/revoke", Map.of());
        assertTrue(revoked.path("revokedAt").isTextual());
        assertFalse(revoked.has("token"));
        assertThrows(io.execvori.control.access.RemoteAccessException.class, () -> access.pair(invitation.path("token").asText()));
        client.post().uri("/api/v1/access/pair").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("token", invitation.path("token").asText())).exchange().expectStatus().isNotFound().expectBody(Void.class);
    }

    private JsonNode post(String path, Object body) throws Exception {
        byte[] result = client.post().uri(path).contentType(MediaType.APPLICATION_JSON).bodyValue(body)
                .exchange().expectStatus().isOk().expectBody().returnResult().getResponseBody();
        assertNotNull(result);
        return RemoteAccessJson.MAPPER.readTree(result);
    }
}
