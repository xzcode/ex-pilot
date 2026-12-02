package io.execvori.runtime.nativeapi;

import io.execvori.domain.Project;
import io.execvori.domain.RunState;
import io.execvori.runtime.spi.CancellationSource;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RunRequest;
import io.execvori.runtime.spi.RuntimeCheckpoint;
import io.execvori.runtime.spi.RuntimeCleanupException;
import io.execvori.runtime.spi.RuntimeEvent;
import io.execvori.runtime.spi.RuntimeJournal;
import io.execvori.runtime.spi.SessionRequest;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Actual MCP subprocess effects remain uncertain even after all owned local resources stop. */
class NativeUncertaintyTest {
    @TempDir Path temporary;

    @Test void lostOrInvalidMcpResultsNeverEmitATerminalEventForTheUncompletedIntent() throws Exception {
        for (String scenario : List.of("wait-call", "exit-after-call", "change-on-call", "bad-output")) {
            Path workspace = workspace();
            MemoryJournal journal = new MemoryJournal();
            FixtureModel model = new FixtureModel();
            List<RuntimeEvent> events = new ArrayList<>();
            try (NativeRuntime runtime = new NativeRuntime(options(scenario), () -> model);
                 var session = runtime.openSession(project(workspace))) {
                assertThrows(RuntimeCleanupException.class, () -> session.execute(request(), events::add,
                        CancellationToken.NONE, (approval, token) -> true, journal), scenario);
            }
            assertEquals("tool-reviewed-call", journal.pending, scenario);
            assertEquals(1, model.requests, scenario);
            assertTrue(model.closed, scenario);
            assertTrue(events.stream().noneMatch(event -> event.type() == EventType.RUN_FINISHED), scenario);
            assertEquals("one reviewed effect\n", Files.readString(workspace.resolve("mcp-result.txt")), scenario);
            assertEquals(List.of("write_note"), Files.readAllLines(workspace.resolve("mcp.calls")), scenario);
            assertStopped(workspace);
        }
    }

    @Test void cancellationAfterAnMcpEffectRetainsItsIntentDespiteConfirmedProcessCleanup() throws Exception {
        Path workspace = workspace();
        MemoryJournal journal = new MemoryJournal();
        FixtureModel model = new FixtureModel();
        List<RuntimeEvent> events = new ArrayList<>();
        CancellationSource cancellation = new CancellationSource();
        try (NativeRuntime runtime = new NativeRuntime(options("wait-call"), () -> model);
             var session = runtime.openSession(project(workspace))) {
            CompletableFuture<Void> result = CompletableFuture.runAsync(() ->
                    assertThrows(RuntimeCleanupException.class, () -> session.execute(request(), events::add,
                            cancellation, (approval, token) -> true, journal)));
            long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            while (!Files.exists(workspace.resolve("mcp.waiting")) && System.nanoTime() < deadline) Thread.sleep(10);
            assertTrue(Files.exists(workspace.resolve("mcp.waiting")), "The actual call must start before canceling");
            cancellation.cancel();
            result.get(5, TimeUnit.SECONDS);
        }
        assertEquals("tool-reviewed-call", journal.pending);
        assertEquals(1, model.requests);
        assertTrue(events.stream().noneMatch(event -> event.type() == EventType.RUN_FINISHED));
        assertEquals("one reviewed effect\n", Files.readString(workspace.resolve("mcp-result.txt")));
        assertStopped(workspace);
    }

    @Test void confirmedToolErrorCompletesItsIntentAndDeniedStartupStillFailsNormally() throws Exception {
        Path workspace = workspace();
        MemoryJournal journal = new MemoryJournal();
        FixtureModel model = new FixtureModel();
        List<RuntimeEvent> events = new ArrayList<>();
        try (NativeRuntime runtime = new NativeRuntime(options("tool-error"), () -> model);
             var session = runtime.openSession(project(workspace))) {
            assertEquals(RunState.SUCCEEDED, session.execute(request(), events::add, CancellationToken.NONE,
                    (approval, token) -> true, journal).state());
        }
        assertNull(journal.pending);
        assertEquals(2, model.requests);
        assertTrue(events.stream().anyMatch(event -> event.payload() instanceof EventPayload.ToolUpdated tool
                && tool.itemId().equals("reviewed-call") && tool.status().equals("failed")));
        assertStopped(workspace);

        Path denied = workspace();
        MemoryJournal refused = new MemoryJournal();
        try (NativeRuntime runtime = new NativeRuntime(options("normal"), () -> fail("Denied startup cannot contact a model"));
             var session = runtime.openSession(project(denied))) {
            assertEquals(RunState.FAILED, session.execute(request(), event -> {}, CancellationToken.NONE,
                    (approval, token) -> false, refused).state());
        }
        assertNull(refused.pending);
        assertFalse(Files.exists(denied.resolve("mcp.pid")));
    }

    private Path workspace() throws Exception {
        Path result = Files.createTempDirectory(temporary, "native-uncertainty-").toRealPath();
        Assumptions.assumeTrue(NativeTools.supportsWorkspace(result), "Native execution uses the actual POSIX scoped profile");
        return result;
    }

    private NativeOptions options(String scenario) throws Exception {
        Path java = Path.of(System.getProperty("java.home"), "bin", System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toRealPath();
        McpOptions.Server server = new McpOptions.Server(List.of(java.toString(), "-cp", System.getProperty("java.class.path"),
                McpServerFixture.class.getName(), scenario), Set.of("write_note"), Set.of());
        McpOptions mcp = new McpOptions(Map.of("fixture", server), Duration.ofSeconds(2), 262144, 64, 8, 65536);
        return new NativeOptions(true, URI.create("http://127.0.0.1:9/v1/chat/completions"), "fixture", "", true,
                Duration.ofSeconds(2), Duration.ofSeconds(20), 8, 24, 1000, 128,
                1_048_576, 2_097_152, 65_536, 16_384, Duration.ofSeconds(3), Map.of(), 262144,
                NativeContextOptions.disabled(), mcp);
    }

    private SessionRequest project(Path workspace) {
        return new SessionRequest(new Project(UUID.randomUUID(), "MCP uncertainty fixture", workspace, Instant.now()));
    }

    private RunRequest request() { return new RunRequest(UUID.randomUUID(), "Make one reviewed synthetic MCP call."); }

    private void assertStopped(Path workspace) throws Exception {
        long pid = Long.parseLong(Files.readString(workspace.resolve("mcp.pid")));
        assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false), "Owned MCP process must actually stop");
    }

    private static final class MemoryJournal implements RuntimeJournal {
        String pending;
        @Override public void save(RuntimeCheckpoint checkpoint) { assertNull(pending); }
        @Override public void begin(String id, String kind, String description) { assertNull(pending); pending = id; }
        @Override public void complete(String id, RuntimeCheckpoint checkpoint) { assertEquals(pending, id); pending = null; }
    }

    private static final class FixtureModel implements NativeModel {
        int requests;
        boolean closed;
        @Override public Turn stream(List<Message> messages, List<ToolDefinition> tools, int completion,
                                     Consumer<String> output, CancellationToken cancellation) {
            assertFalse(closed);
            if (++requests == 1) return new Turn("", List.of(new ToolCall("reviewed-call",
                    McpClient.modelName("fixture", "write_note"), "{\"message\":\"one reviewed effect\"}")), new Usage(10, 2, 12));
            assertEquals(2, requests, "No MCP operation may be replayed");
            assertEquals("tool", messages.getLast().role());
            assertTrue(messages.getLast().content().contains("\"error\":true"));
            return new Turn("The confirmed tool error was retained.", List.of(), new Usage(10, 2, 12));
        }
        @Override public void close() { closed = true; }
    }
}
