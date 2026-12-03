package io.execvori.server;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.JsonNode;
import io.execvori.control.store.ExecutionStore;
import io.execvori.domain.Session;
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
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class HarnessApiTest {
    @TempDir static Path directory;
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        registry.add("execvori.database.path", () -> directory.resolve("harness-api.db").toString());
    }
    @LocalServerPort int port;
    @Autowired ExecutionStore store;
    WebTestClient client;
    @BeforeEach void connect() {
        client=WebTestClient.bindToServer().baseUrl("http://127.0.0.1:"+port).responseTimeout(Duration.ofSeconds(15)).build();
    }

    @Test
    void realHttpCrudRejectsUnknownFieldsNonintegerRevisionAndCrossProjectSelection() {
        String project=project(), other=project();
        String base="/api/v1/harness/projects/"+project+"/memories";
        assertEquals(0,get(base).path("revision").asLong());
        JsonNode saved=post(base,Map.of("revision",0,"title","Project rules","content","Preserve explicit approval."));
        String id=saved.path("entry").path("id").asText();
        for(Object body:List.of(
                Map.of("revision",1,"title","Changed","content","No","permissions","all"),
                Map.of("revision",1.5,"title","Changed","content","No"),
                Map.of("revision",-1,"title","Changed","content","No"),
                Map.of("revision",1,"title",17,"content","No"))) {
            client.post().uri(base+"/"+id).contentType(MediaType.APPLICATION_JSON).bodyValue(body)
                    .exchange().expectStatus().isBadRequest();
        }
        assertEquals(1,get(base).path("revision").asLong());
        client.post().uri(base+"/"+id+"/delete").contentType(MediaType.APPLICATION_JSON).bodyValue(Map.of("revision",0))
                .exchange().expectStatus().isEqualTo(409);
        String otherSession=post("/api/v1/sessions",Map.of("projectId",other,"runtimeId","stub")).path("id").asText();
        client.post().uri("/api/v1/harness/sessions/"+otherSession+"/context-preview").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("prompt","Task","memoryIds",List.of(id))).exchange().expectStatus().isNotFound();
        client.get().uri(base+"?limit=0").exchange().expectStatus().isBadRequest();
        var updated=post(base+"/"+id,Map.of("revision",1,"title","Updated rules","content","Updated note"));
        assertEquals(2,updated.path("revision").asLong());
        post(base+"/"+id+"/delete",Map.of("revision",2));
        assertEquals(0,get(base).path("total").asLong());
        assertEquals(3,get(base).path("revision").asLong());
    }

    @Test
    void reviewedSubmissionReplaysFrozenReceiptAfterMemoryDeletionAndRejectsNewBody() {
        String project=project();String memoryBase="/api/v1/harness/projects/"+project+"/memories";
        String memory=post(memoryBase,Map.of("revision",0,"title","Pinned note","content","Original memory body")).path("entry").path("id").asText();
        String session=post("/api/v1/sessions",Map.of("projectId",project,"runtimeId","stub")).path("id").asText();
        String base="/api/v1/harness/sessions/"+session;
        JsonNode review=post(base+"/context-preview",Map.of("prompt","Run this fixture","memoryIds",List.of(memory)));
        assertEquals("stub",review.path("runtimeId").asText());
        assertEquals(1,review.path("memories").size());
        String hash=review.path("contextSha256").asText();assertEquals(64,hash.length());
        var body=Map.of("prompt","Run this fixture","memoryIds",List.of(memory),"memoryRevision",1,"contextSha256",hash);
        client.post().uri(base+"/runs").contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange().expectStatus().isBadRequest();
        JsonNode result=start(base+"/runs",body,"same-turn");
        String run=result.path("run").path("run").path("id").asText();assertFalse(run.isBlank());
        assertEquals(hash,result.path("context").path("contextSha256").asText());
        post(memoryBase+"/"+memory+"/delete",Map.of("revision",1));
        client.post().uri(base+"/runs").header("Idempotency-Key","different-turn").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body).exchange().expectStatus().isEqualTo(409);
        JsonNode replay=start(base+"/runs",body,"same-turn");
        assertEquals(run,replay.path("run").path("run").path("id").asText());
        assertEquals("Original memory body",get("/api/v1/harness/runs/"+run+"/context").path("memories").get(0).path("content").asText());
        client.post().uri(base+"/runs").header("Idempotency-Key","same-turn").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("prompt","Changed task","memoryIds",List.of(memory),"memoryRevision",1,"contextSha256",hash))
                .exchange().expectStatus().isEqualTo(409);
        assertEquals(1,get("/api/v1/runs?sessionId="+session).size());
    }

    @Test
    void remoteSessionCannotUseLocalContextSubmissionPath() {
        UUID project=UUID.fromString(project());
        Session remote=store.createSession(new Session(UUID.randomUUID(),project,"remote",Instant.now()));
        client.post().uri("/api/v1/harness/sessions/"+remote.id()+"/context-preview")
                .contentType(MediaType.APPLICATION_JSON).bodyValue(Map.of("prompt","Task","memoryIds",List.of()))
                .exchange().expectStatus().isEqualTo(409);
        assertTrue(store.listRuns(remote.id(),100,0).isEmpty());
    }

    private String project() {
        return post("/api/v1/projects",Map.of("name","Memory API fixture","workspace",directory.resolve(UUID.randomUUID().toString()).toString())).path("id").asText();
    }
    private JsonNode start(String path,Object body,String key) {
        return client.post().uri(path).header("Idempotency-Key",key).contentType(MediaType.APPLICATION_JSON).bodyValue(body)
                .exchange().expectStatus().isOk().expectBody(JsonNode.class).returnResult().getResponseBody();
    }
    private JsonNode post(String path,Object body) {
        return client.post().uri(path).contentType(MediaType.APPLICATION_JSON).bodyValue(body)
                .exchange().expectStatus().isOk().expectBody(JsonNode.class).returnResult().getResponseBody();
    }
    private JsonNode get(String path) {
        return client.get().uri(path).exchange().expectStatus().isOk().expectBody(JsonNode.class).returnResult().getResponseBody();
    }
}
