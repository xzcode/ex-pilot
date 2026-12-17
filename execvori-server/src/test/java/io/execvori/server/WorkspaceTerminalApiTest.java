package io.execvori.server;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.JsonNode;
import io.execvori.control.ExecutionService;
import io.execvori.control.store.ExecutionStore;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.TerminalLease;
import io.execvori.control.store.TerminalStore;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties="execvori.terminal.enabled=true")
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@EnabledOnOs({OS.LINUX,OS.MAC,OS.WINDOWS})
@Timeout(50)
class WorkspaceTerminalApiTest {
    @TempDir static Path directory;
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        registry.add("execvori.database.path",()->directory.resolve("terminal-api.db").toString());
    }
    @LocalServerPort int port;
    @Autowired ExecutionService executions;
    @Autowired ExecutionStore storage;

    @Test void actualPtyInputResizeStopAndExplicitRecoveryPreserveOwnership() throws Exception {
        Path root=Files.createDirectory(directory.resolve("terminal-workspace")).toRealPath();
        assertNotNull(storage.workspaceDirectoryIdentity(root));
        var project=executions.createProject("Terminal test",root.toString());
        var session=executions.createSession(project.id(),"stub");
        var store=(TerminalStore)storage;
        var client=WebTestClient.bindToServer().baseUrl("http://127.0.0.1:"+port)
                .responseTimeout(Duration.ofSeconds(20)).build();
        UUID terminal=UUID.randomUUID(),other=UUID.randomUUID();
        String base="/api/v1/projects/"+project.id()+"/terminals";
        String path=base+"/"+terminal;
        var start=Map.of("confirmedWorkspace",root.toString(),"confirmUnrestrictedShell",true,"columns",80,"rows",24);
        client.get().uri(base+"/availability").exchange().expectStatus().isOk().expectBody().jsonPath("$.available").isEqualTo(true);
        client.post().uri(path+"/start").bodyValue(start).exchange().expectStatus().isForbidden();
        assertTrue(store.findTerminal(terminal).isEmpty());
        executions.authorizeWorkspace(project.id(),root.toString(),true);
        client.post().uri(path+"/start").bodyValue(Map.of("confirmedWorkspace",root.toString(),"confirmUnrestrictedShell",false,"columns",80,"rows",24))
                .exchange().expectStatus().isBadRequest();
        client.post().uri(path+"/start").bodyValue(start).exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.lease.state").isEqualTo("ACTIVE").jsonPath("$.connected").isEqualTo(true);
        var lease=store.findTerminal(terminal).orElseThrow();
        assertTrue(lease.processId()>0);
        assertNotNull(lease.processStartedAt());
        client.post().uri(path+"/start").bodyValue(start).exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.lease.processId").isEqualTo(lease.processId().intValue());
        client.post().uri(base+"/"+other+"/start").bodyValue(start).exchange().expectStatus().is4xxClientError();
        assertThrows(StoreConflictException.class,()->executions.startRun(session.id(),"blocked while terminal owns workspace","normal"));

        client.post().uri(path+"/resize").bodyValue(Map.of("columns",97,"rows",31)).exchange().expectStatus().isOk();
        boolean windows=System.getProperty("os.name","").startsWith("Windows");
        if(windows){
            send(client,path,"echo LIVE-^PTY\r");
            awaitOutput(client,path,text->text.contains("LIVE-PTY"));
            send(client,path,"exit /b 7\r");
        }else{
            send(client,path,"printf 'LIVE-%s\\n' 'PTY'; stty size\r");
            awaitOutput(client,path,text->text.contains("LIVE-PTY")&&text.contains("31 97"));
            send(client,path,"exit 7\r");
        }
        awaitStatus(client,path,status->status.path("lease").path("state").asText().equals("RECOVERY_REQUIRED")
                &&status.path("cleanupConfirmed").asBoolean());
        assertThrows(StoreConflictException.class,()->executions.startRun(session.id(),"still blocked","normal"));
        client.post().uri(path+"/input").bodyValue(Map.of("data","YQ==")).exchange().expectStatus().isEqualTo(409);
        client.post().uri(path+"/reconcile").bodyValue(Map.of("confirmAllProcessesStoppedAndWorkspaceReviewed",false))
                .exchange().expectStatus().isBadRequest();
        client.post().uri(path+"/reconcile").bodyValue(Map.of("confirmAllProcessesStoppedAndWorkspaceReviewed",true))
                .exchange().expectStatus().isOk().expectBody().jsonPath("$.lease.state").isEqualTo("RELEASED");
        assertFalse(storage.hasUnfinishedWorkspaceWork(root.toString()));

        UUID second=UUID.randomUUID();
        String secondPath=base+"/"+second;
        client.post().uri(secondPath+"/start").bodyValue(start).exchange().expectStatus().isOk();
        var running=store.findTerminal(second).orElseThrow();
        executions.authorizeWorkspace(project.id(),root.toString(),false);
        awaitStatus(client,secondPath,status->status.path("lease").path("state").asText().equals("RECOVERY_REQUIRED")
                &&status.path("cleanupConfirmed").asBoolean());
        assertFalse(ProcessHandle.of(running.processId()).map(ProcessHandle::isAlive).orElse(false));
        client.get().uri(secondPath+"/output").exchange().expectStatus().isForbidden();
        client.post().uri(secondPath+"/resize").bodyValue(Map.of("columns",80,"rows",24)).exchange().expectStatus().is4xxClientError();
        client.post().uri(secondPath+"/reconcile").bodyValue(Map.of("confirmAllProcessesStoppedAndWorkspaceReviewed",true))
                .exchange().expectStatus().isOk().expectBody().jsonPath("$.lease.state").isEqualTo("RELEASED");
        assertFalse(storage.hasUnfinishedWorkspaceWork(root.toString()));
    }

    private static void send(WebTestClient client,String path,String text) {
        String data=Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
        client.post().uri(path+"/input").bodyValue(Map.of("data",data)).exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.queued").isEqualTo(true);
    }
    private static void awaitOutput(WebTestClient client,String path,Predicate<String> expected) throws Exception {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();long offset=0;
        long deadline=System.nanoTime()+Duration.ofSeconds(12).toNanos();
        while (System.nanoTime()<deadline) {
            var result=client.get().uri(path+"/output?after="+offset).exchange().expectStatus().isOk()
                    .expectBody(JsonNode.class).returnResult().getResponseBody();
            assertNotNull(result);
            assertFalse(result.path("truncated").asBoolean());
            bytes.write(Base64.getDecoder().decode(result.path("bytes").asText()));
            offset=result.path("nextOffset").asLong();
            if (expected.test(bytes.toString(StandardCharsets.UTF_8))) return;
            Thread.sleep(50);
        }
        fail("Expected actual PTY output was not received");
    }
    private static void awaitStatus(WebTestClient client,String path,Predicate<JsonNode> expected) throws Exception {
        long deadline=System.nanoTime()+Duration.ofSeconds(15).toNanos();
        JsonNode status=null;
        while (System.nanoTime()<deadline) {
            status=client.get().uri(path).exchange().expectStatus().isOk()
                    .expectBody(JsonNode.class).returnResult().getResponseBody();
            if (status!=null&&expected.test(status)) return;
            Thread.sleep(50);
        }
        fail("Expected terminal status not reached: "+status);
    }
}
