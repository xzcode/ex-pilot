package io.execvori.server;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.execvori.control.ExecutionService;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.workbench.ProfileRuntime;
import io.execvori.domain.RunState;
import io.execvori.runtime.nativeapi.NativeOptions;
import io.execvori.runtime.nativeapi.NativeRuntime;
import io.execvori.runtime.nativeapi.NativeTools;
import io.execvori.storage.SqliteExecutionStore;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class WorkbenchNativeConversationTest {
    @TempDir Path directory;
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void realNativeHttpFollowUpActuallyReceivesReviewedPriorUserAndAssistantContentAtNewModel() throws Exception {
        Path workspace = Files.createDirectory(directory.resolve("work")).toRealPath();
        assumeTrue(NativeTools.supportsWorkspace(workspace), "The native secure-directory file profile is unavailable on this platform");
        List<JsonNode> requests = new CopyOnWriteArrayList<>();
        HttpServer model = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        model.createContext("/chat", exchange -> {
            JsonNode request = JSON.readTree(exchange.getRequestBody()); requests.add(request);
            String answer = requests.size() == 1 ? "The sapphire choice is preserved." : "I can see the earlier sapphire choice and new task.";
            String identity = "\"id\":\"m14-conversation-fixture\",\"object\":\"chat.completion.chunk\",\"model\":"
                    + JSON.writeValueAsString(request.path("model").textValue()) + ",";
            String body = "data: {" + identity + "\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":" + JSON.writeValueAsString(answer)
                    + "},\"finish_reason\":null}]}\n\n"
                    + "data: {" + identity + "\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n"
                    + "data: {" + identity + "\"choices\":[],\"usage\":{\"prompt_tokens\":20,\"completion_tokens\":10,\"total_tokens\":30}}\n\n"
                    + "data: [DONE]\n\n";
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            byte[] data = body.getBytes(StandardCharsets.UTF_8); exchange.sendResponseHeaders(200, data.length);
            exchange.getResponseBody().write(data); exchange.close();
        });
        model.start();
        URI endpoint = URI.create("http://127.0.0.1:" + model.getAddress().getPort() + "/chat");
        var original = profile("initial", "first-model", endpoint);
        var switched = profile("switched", "second-model", endpoint);
        try (var store = new SqliteExecutionStore(directory.resolve("native.db"));
             var service = new ExecutionService(store, 1, List.of(original, switched))) {
            var project = service.createProject("Actual HTTP conversation", workspace.toString());
            service.authorizeWorkspace(project.id(), workspace.toString(), true);
            var session = service.createSession(project.id(), original.binding().runtimeId());
            var first = service.startRun(session.id(), "Remember that the design uses sapphire", "normal");
            await(service, first.run().id());
            var context = service.followUpContext(first.run().id());
            var second = service.followUp(first.run().id(), switched.binding().runtimeId(), "Continue by adding a settings panel",
                    context.sha256(), "explicit-follow-up");
            await(service, second.attempt().run().id());
            assertEquals(2, requests.size());
            assertEquals("first-model", requests.get(0).path("model").textValue());
            assertEquals("second-model", requests.get(1).path("model").textValue());
            String sent = requests.get(1).path("messages").toString();
            assertTrue(sent.contains("Remember that the design uses sapphire"));
            assertTrue(sent.contains("The sapphire choice is preserved."));
            assertTrue(sent.contains("Continue by adding a settings panel"));
            assertTrue(sent.contains(context.sha256()));
            assertNotEquals(session.id(), second.session().id()); assertFalse(second.providerThreadResumed());
            var usage = service.workbenchUsage(second.attempt().run().id());
            assertEquals(30, usage.totalTokens()); assertEquals("second-model", usage.model());
            assertEquals("Continue by adding a settings panel", usage.userPrompt());
            assertEquals("complete", usage.usageCoverage());
            assertEquals(first.run().id(), usage.sourceRunId());
            assertEquals("workbench-checkpoint-v1", store.findCheckpoint(second.attempt().run().id()).orElseThrow().checkpoint().format());
            assertEquals(second.attempt().run().id(), service.followUp(first.run().id(), switched.binding().runtimeId(),
                    "Continue by adding a settings panel", context.sha256(), "explicit-follow-up").attempt().run().id());
            assertEquals(2, requests.size(), "An idempotent response recovery performs no additional model request");
        } finally { model.stop(0); }
    }

    private static ProfileRuntime profile(String id, String name, URI endpoint) {
        NativeOptions options = new NativeOptions(true, endpoint, name, "", true,
                Duration.ofSeconds(4), Duration.ofSeconds(10), 4, 4, 1000, 128, 262144, 262144,
                16384, 1024, Duration.ofSeconds(3), Map.of(), 131072);
        return new ProfileRuntime(new ProfileRuntime.Binding("workbench-" + id, "Fixture " + id, "native-api", name,
                ProfileRuntime.Policy.AUTO_READ, "", null, null, null, (id.equals("initial") ? "a" : "b").repeat(64)),
                new NativeRuntime(options), true);
    }

    private static void await(ExecutionService service, UUID runId) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime() < deadline) {
            var run = service.run(runId);
            if (run.run().state().isTerminal()) {
                assertEquals(RunState.SUCCEEDED, run.run().state());
                try { service.followUpContext(runId); return; } catch (StoreConflictException cleanup) { }
            }
            Thread.sleep(10);
        }
        fail("Native fixture did not complete: " + service.run(runId));
    }
}
