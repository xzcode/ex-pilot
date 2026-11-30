package io.execvori.server;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.execvori.control.store.ExecutionStore;
import io.execvori.domain.ManagedWorktree;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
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
class ManagedWorktreeApiTest {
    @TempDir static Path directory;
    @LocalServerPort int port;
    @Autowired ExecutionStore store;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("execvori.database.path", () -> directory.resolve("managed-api.db").toString());
    }

    @Test
    void realHttpLifecycleRequiresSourceGrantExactPathAndExplicitStoppedProcessReconciliation() throws Exception {
        WebTestClient client = WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port)
                .responseTimeout(Duration.ofSeconds(15)).build();
        Path root = Files.createDirectory(directory.resolve("source")).toRealPath();
        git(root, "init");
        git(root, "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid", "commit", "--allow-empty", "-m", "seed");
        Path checkout = root.getParent().resolve("api checkout");
        JsonNode parent = post(client, "/api/v1/projects", Map.of("name", "Source", "workspace", root.toString()));
        String base = "/api/v1/projects/" + parent.path("id").asText();
        Map<String, String> create = Map.of("name", "Managed", "workspace", checkout.toString(), "branch", "api-managed");
        client.post().uri(base + "/managed-worktrees").contentType(MediaType.APPLICATION_JSON).bodyValue(create)
                .exchange().expectStatus().isForbidden().expectBody(Void.class);
        post(client, base + "/execution-authorization", Map.of("workspace", root.toString(), "authorized", true));
        JsonNode managed = post(client, base + "/managed-worktrees", create);
        assertEquals("READY", managed.path("state").asText());
        String action = base + "/managed-worktrees/" + managed.path("id").asText();
        String child = "/api/v1/projects/" + managed.path("projectId").asText();
        client.get().uri(child + "/execution-authorization").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.authorized").isEqualTo(false);
        client.get().uri("/api/v1/sessions/" + managed.path("sessionId").asText()).exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.projectId").isEqualTo(managed.path("projectId").asText());
        for (Object stopped : List.of(false, "true", 1)) {
            client.post().uri(action + "/reconcile").contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(Map.of("confirmedWorkspace", checkout.toString(), "confirmedStopped", stopped))
                    .exchange().expectStatus().isBadRequest().expectBody(Void.class);
        }
        client.post().uri(action + "/reconcile").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("confirmedWorkspace", checkout.toString())).exchange().expectStatus().isBadRequest().expectBody(Void.class);
        client.post().uri(action + "/remove").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("confirmedWorkspace", root.toString())).exchange().expectStatus().isBadRequest().expectBody(Void.class);
        Files.writeString(checkout.resolve("precious.txt"), "keep local data");
        client.post().uri(action + "/remove").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("confirmedWorkspace", checkout.toString())).exchange().expectStatus().isEqualTo(409)
                .expectBody().jsonPath("$.code").isEqualTo("WORKTREE_CONFLICT");
        assertTrue(Files.exists(checkout.resolve("precious.txt")));
        Files.delete(checkout.resolve("precious.txt"));
        UUID worktreeId = UUID.fromString(managed.path("id").asText());
        store.transitionManagedWorktree(worktreeId, ManagedWorktree.State.READY, ManagedWorktree.State.REMOVING, null, Instant.now());
        store.recoverInterruptedWorktrees(Instant.now());
        post(client, action + "/reconcile", Map.of("confirmedWorkspace", checkout.toString(), "confirmedStopped", true));
        assertEquals("REMOVED", post(client, action + "/remove", Map.of("confirmedWorkspace", checkout.toString())).path("state").asText());
        client.get().uri(base + "/managed-worktrees?limit=1&offset=0").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$[0].state").isEqualTo("REMOVED");
        client.get().uri(base + "/managed-worktrees?limit=1&offset=1").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.length()").isEqualTo(0);
        assertFalse(Files.exists(checkout));
        assertEquals(managed.path("sessionId").asText(), store.findSession(UUID.fromString(managed.path("sessionId").asText())).orElseThrow().id().toString());
    }

    private static JsonNode post(WebTestClient client, String path, Object body) {
        JsonNode result = client.post().uri(path).contentType(MediaType.APPLICATION_JSON).bodyValue(body)
                .exchange().expectStatus().isOk().expectBody(JsonNode.class).returnResult().getResponseBody();
        assertNotNull(result);
        return result;
    }

    private static void git(Path root, String... arguments) throws Exception {
        var command = new ArrayList<>(List.of("git", "-C", root.toString()));
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        assertTrue(process.waitFor(10, TimeUnit.SECONDS));
        assertEquals(0, process.exitValue(), new String(process.getInputStream().readAllBytes()));
    }
}
