package io.execvori.server;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.execvori.control.ExecutionService;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.workbench.ProfileRuntime;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.Project;
import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.domain.WorkspaceAuthorization;
import io.execvori.runtime.nativeapi.NativeOptions;
import io.execvori.runtime.nativeapi.NativeRuntime;
import io.execvori.runtime.nativeapi.NativeTools;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RunRequest;
import io.execvori.runtime.spi.SessionRequest;
import io.execvori.storage.SqliteExecutionStore;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class WorkbenchNativeConversationTest {
    @TempDir Path directory;
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void realNativeHttpReceivesLongTemplatedConversationAcrossMultipleTurnsAndRestoresItsExactCheckpoint() throws Exception {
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
        String instructions = "Preserve the sapphire design.\n" + "t".repeat(8000);
        var original = profile("initial", "first-model", endpoint, instructions, 262144);
        var switched = profile("switched", "second-model", endpoint, instructions, 262144);
        try (var store = new SqliteExecutionStore(directory.resolve("native.db"));
             var service = new ExecutionService(store, 1, List.of(original, switched))) {
            var project = service.createProject("Actual HTTP conversation", workspace.toString());
            service.authorizeWorkspace(project.id(), workspace.toString(), true);
            var session = service.createSession(project.id(), original.binding().runtimeId());
            String originalTask = "Remember that the design uses sapphire\n" + "x".repeat(15000);
            String nextTask = "Continue by adding a settings panel\n" + "y".repeat(12000);
            var first = service.startRun(session.id(), originalTask, "normal");
            await(service, first.run().id());
            var context = service.followUpContext(first.run().id());
            var second = service.followUp(first.run().id(), switched.binding().runtimeId(), nextTask,
                    context.sha256(), "explicit-follow-up");
            await(service, second.attempt().run().id());
            assertEquals(2, requests.size());
            assertEquals("first-model", requests.get(0).path("model").textValue());
            assertEquals("second-model", requests.get(1).path("model").textValue());
            assertTrue(requests.get(0).path("messages").get(1).path("content").textValue().length() > 16384,
                    "A valid original task plus its frozen template exceeds the old adapter cap");
            assertTrue(second.attempt().prompt().length() > 16384);
            String sent = requests.get(1).path("messages").toString();
            assertTrue(sent.contains("Remember that the design uses sapphire"));
            assertTrue(sent.contains("The sapphire choice is preserved."));
            assertTrue(sent.contains("Continue by adding a settings panel"));
            assertTrue(sent.contains("Preserve the sapphire design."));
            assertTrue(sent.contains(context.sha256()));
            assertNotEquals(session.id(), second.session().id()); assertFalse(second.providerThreadResumed());
            var usage = service.workbenchUsage(second.attempt().run().id());
            assertEquals(30, usage.totalTokens()); assertEquals("second-model", usage.model());
            assertEquals(nextTask, usage.userPrompt());
            assertEquals("complete", usage.usageCoverage());
            assertEquals(first.run().id(), usage.sourceRunId());
            var checkpoint = store.findCheckpoint(second.attempt().run().id()).orElseThrow().checkpoint();
            assertEquals("workbench-checkpoint-v1", checkpoint.format());
            try (var resumed = switched.resumeSession(new SessionRequest(project), checkpoint.content())) {
                assertThrows(IllegalArgumentException.class, () -> resumed.execute(
                        new RunRequest(UUID.randomUUID(), second.attempt().prompt() + " changed"), event -> {}, CancellationToken.NONE));
                assertEquals(RunState.SUCCEEDED, resumed.execute(
                        new RunRequest(UUID.randomUUID(), second.attempt().prompt()), event -> {}, CancellationToken.NONE).state());
            }
            assertEquals(2, requests.size(), "Restoring the completed long-input checkpoint must not repeat the model turn");

            var carried = service.followUpContext(second.attempt().run().id());
            var third = service.followUp(second.attempt().run().id(), switched.binding().runtimeId(), "Add tests for the settings panel",
                    carried.sha256(), "explicit-third-turn");
            await(service, third.attempt().run().id());
            assertEquals(3, requests.size());
            String thirdInput = requests.get(2).path("messages").get(1).path("content").textValue();
            assertTrue(thirdInput.length() > 16384);
            assertTrue(thirdInput.contains(originalTask)); assertTrue(thirdInput.contains(nextTask));
            assertTrue(thirdInput.contains("The sapphire choice is preserved."));
            assertTrue(thirdInput.contains("Add tests for the settings panel"));
            assertEquals(second.attempt().run().id(), service.followUp(first.run().id(), switched.binding().runtimeId(),
                    nextTask, context.sha256(), "explicit-follow-up").attempt().run().id());
            assertEquals(3, requests.size(), "An idempotent response recovery performs no additional model request");
        } finally { model.stop(0); }
    }

    @Test
    void unicodeAndJsonEscapingByteLimitsRejectBeforeNewRunOrFollowUpRowsAndModelActivity() throws Exception {
        Path workspace = Files.createDirectory(directory.resolve("budget-work")).toRealPath();
        assumeTrue(NativeTools.supportsWorkspace(workspace), "The native secure-directory file profile is unavailable on this platform");
        AtomicInteger requests = new AtomicInteger();
        HttpServer model = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        model.createContext("/chat", exchange -> { requests.incrementAndGet(); exchange.sendResponseHeaders(500, -1); exchange.close(); });
        model.start();
        URI endpoint = URI.create("http://127.0.0.1:" + model.getAddress().getPort() + "/chat");
        var target = profile("budget", "budget-model", endpoint, "", 262144);
        var small = profile("small", "small-model", endpoint, "Template guidance.\n" + "t".repeat(8000), 8192);
        try (var store = new SqliteExecutionStore(directory.resolve("budget.db"))) {
            var project = store.createProject(new Project(UUID.randomUUID(), "Historical context fixture", workspace, Instant.now()));
            store.saveWorkspaceAuthorization(new WorkspaceAuthorization(project.id(), workspace.toString(), true, Instant.now()));
            var sourceSession = store.createSession(new Session(UUID.randomUUID(), project.id(), target.binding().runtimeId(), Instant.now()));
            // Historical transcripts exercise admission boundaries; these rows do not claim model execution.
            List<ManagedRun> sources = List.of(historical(store, sourceSession, "汉".repeat(100000)),
                    historical(store, sourceSession, "\u0001".repeat(46000)));
            try (var service = new ExecutionService(store, 1, List.of(target, small))) {
                for (ManagedRun source : sources) {
                    var context = service.followUpContext(source.run().id());
                    assertTrue(context.characterCount() < context.maxContextChars());
                    var refusal = assertThrows(IllegalArgumentException.class, () -> service.followUp(source.run().id(),
                            target.binding().runtimeId(), "Continue", context.sha256(), "too-many-bytes-" + source.run().id()));
                    assertTrue(refusal.getMessage().contains("context/request budget"));
                    assertEquals(1, store.listSessions(project.id(), 100, 0).size());
                    assertEquals(2, store.listRuns(null, 100, 0).size());
                }
                var directSession = service.createSession(project.id(), small.binding().runtimeId());
                var refusal = assertThrows(IllegalArgumentException.class,
                        () -> service.startRun(directSession.id(), "A short direct task", "normal", "template-budget"));
                assertTrue(refusal.getMessage().contains("context/request budget"));
                assertEquals(2, store.listRuns(null, 100, 0).size());
                assertEquals(0, requests.get(), "Admission preflight must perform no model request");
            }
        } finally { model.stop(0); }
    }

    private static ManagedRun historical(SqliteExecutionStore store, Session session, String assistant) {
        Instant now = Instant.now();
        var run = store.createRun(new ManagedRun(Run.queued(UUID.randomUUID(), session.id(), now), "Earlier user task", "normal", null));
        store.append(run.run().id(), UUID.randomUUID(), "control", EventType.STATE_CHANGED,
                new EventPayload.StateChanged(RunState.QUEUED, RunState.RUNNING), RunState.QUEUED, RunState.RUNNING, now);
        store.append(run.run().id(), UUID.randomUUID(), session.runtimeId(), EventType.TEXT_DELTA,
                new EventPayload.TextDelta(assistant), RunState.RUNNING, RunState.RUNNING, now);
        store.append(run.run().id(), UUID.randomUUID(), session.runtimeId(), EventType.RUN_FINISHED,
                new EventPayload.RunFinished(RunState.SUCCEEDED, "Stored fixture"), RunState.RUNNING, RunState.SUCCEEDED, now);
        return store.findRun(run.run().id()).orElseThrow();
    }

    private static ProfileRuntime profile(String id, String name, URI endpoint, String instructions, int contextBytes) {
        NativeOptions options = new NativeOptions(true, endpoint, name, "", true,
                Duration.ofSeconds(4), Duration.ofSeconds(10), 4, 4, 1000, 128, 1048576, 262144,
                16384, 1024, Duration.ofSeconds(3), Map.of(), contextBytes);
        return new ProfileRuntime(new ProfileRuntime.Binding("workbench-" + id, "Fixture " + id, "native-api", name,
                ProfileRuntime.Policy.AUTO_READ, instructions, null, null, null, (id.equals("initial") ? "a" : "b").repeat(64)),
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
