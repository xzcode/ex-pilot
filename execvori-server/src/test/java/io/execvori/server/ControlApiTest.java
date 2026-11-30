package io.execvori.server;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.reactive.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
class ControlApiTest {
    @Autowired
    WebTestClient client;

    @Test
    void healthAndCapabilitiesDescribeOnlyImplementedM0Features() {
        client.get().uri("/actuator/health").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("UP");
        client.get().uri("/api/v1/system").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.name").isEqualTo("Execvori EX")
                .jsonPath("$.milestone").isEqualTo("M0")
                .jsonPath("$.storageMode").isEqualTo("IN_MEMORY")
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
        client.get().uri("/api/v1/sessions").exchange().expectStatus().isNotFound();
        client.get().uri("/actuator/env").exchange().expectStatus().isNotFound();
    }
}
