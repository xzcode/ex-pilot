package io.execvori.server;

import static org.junit.jupiter.api.Assertions.*;
import io.execvori.control.store.AttachmentStore;
import io.execvori.control.store.ExecutionStore;
import io.execvori.domain.Project;
import io.execvori.domain.Session;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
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

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"execvori.attachments.max-file-bytes=16", "execvori.attachments.max-session-bytes=32",
                "execvori.attachments.max-total-bytes=64", "execvori.attachments.max-session-count=4"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SessionAttachmentApiTest {
    @TempDir static Path directory;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("execvori.database.path", () -> directory.resolve("attachment-api.db").toString());
    }

    @LocalServerPort int port;
    @Autowired ExecutionStore store;

    @Test
    void uploadListDownloadDeleteAndRejectWrongHashSizeOrSession() {
        var client = WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port)
                .responseTimeout(Duration.ofSeconds(15)).build();
        UUID project = UUID.randomUUID(), first = UUID.randomUUID(), second = UUID.randomUUID(), id = UUID.randomUUID();
        Instant now = Instant.now();
        store.createProject(new Project(project, "Attachment API", directory, now));
        store.createSession(new Session(first, project, "stub", now));
        store.createSession(new Session(second, project, "stub", now));
        byte[] bytes = {0, 1, 2, 3, (byte) 255};
        String hash = AttachmentStore.sha256(bytes);
        String path = "/api/v1/sessions/" + first + "/attachments";
        String other = "/api/v1/sessions/" + second + "/attachments";
        client.post().uri(path + "/" + id + "?name=sample.png&mediaType=image/png")
                .contentType(MediaType.APPLICATION_OCTET_STREAM).header("X-Content-SHA256", hash)
                .bodyValue(bytes).exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.id").isEqualTo(id.toString()).jsonPath("$.sha256").isEqualTo(hash)
                .jsonPath("$.sizeBytes").isEqualTo(bytes.length);
        client.post().uri(path + "/" + UUID.randomUUID() + "?name=wrong.bin")
                .contentType(MediaType.APPLICATION_OCTET_STREAM).header("X-Content-SHA256", "0".repeat(64))
                .bodyValue(bytes).exchange().expectStatus().isBadRequest();
        byte[] large = new byte[17];
        client.post().uri(path + "/" + UUID.randomUUID() + "?name=large.bin")
                .contentType(MediaType.APPLICATION_OCTET_STREAM).header("X-Content-SHA256", AttachmentStore.sha256(large))
                .bodyValue(large).exchange().expectStatus().isEqualTo(413);
        client.get().uri(path).exchange().expectStatus().isOk().expectBody().jsonPath("$.length()").isEqualTo(1);
        client.post().uri("/api/v1/runs").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(java.util.Map.of("sessionId", first.toString(), "prompt", "Review this image", "scenario", "normal",
                        "attachments", java.util.List.of(java.util.Map.of("id", id.toString(), "sha256", hash))))
                .exchange().expectStatus().isBadRequest();
        client.get().uri("/api/v1/runs?sessionId=" + first).exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.length()").isEqualTo(0);
        client.get().uri(other).exchange().expectStatus().isOk().expectBody().jsonPath("$.length()").isEqualTo(0);
        client.get().uri(other + "/" + id + "/content").exchange().expectStatus().isNotFound();
        client.delete().uri(other + "/" + id).exchange().expectStatus().isNotFound();
        byte[] returned = client.get().uri(path + "/" + id + "/content").exchange()
                .expectStatus().isOk().expectHeader().contentType(MediaType.APPLICATION_OCTET_STREAM)
                .expectHeader().valueEquals("X-Content-SHA256", hash)
                .expectHeader().valueEquals("X-Content-Type-Options", "nosniff")
                .expectHeader().exists("Content-Disposition").expectBody().returnResult().getResponseBody();
        assertArrayEquals(bytes, returned);
        client.delete().uri(path + "/" + id).exchange().expectStatus().isNoContent();
        client.get().uri(path + "/" + id + "/content").exchange().expectStatus().isNotFound();
    }
}
