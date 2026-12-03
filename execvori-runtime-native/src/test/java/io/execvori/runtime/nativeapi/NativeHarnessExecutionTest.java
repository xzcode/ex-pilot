package io.execvori.runtime.nativeapi;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.execvori.domain.Project;
import io.execvori.domain.RunState;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.RunRequest;
import io.execvori.runtime.spi.RuntimeCheckpoint;
import io.execvori.runtime.spi.RuntimeCleanupException;
import io.execvori.runtime.spi.RuntimeEvent;
import io.execvori.runtime.spi.RuntimeJournal;
import io.execvori.runtime.spi.RuntimePauseException;
import io.execvori.runtime.spi.SessionRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NativeHarnessExecutionTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path workspace;

    @BeforeEach void requireSupportedProfile() throws Exception {
        Assumptions.assumeTrue(NativeTools.supportsWorkspace(workspace.toRealPath()),
                "Native file execution requires POSIX link counts and SecureDirectoryStream");
    }

    @Test void plannedProgressIsDurableAcrossPauseWithoutReplayingItsInternalTool() throws Exception {
        MemoryJournal before = new MemoryJournal(); before.pauseAfter = "tool-plan-1";
        var options = NativeHarnessTest.options(262_144);
        ScriptedModel initial = new ScriptedModel(turn("", NativeHarnessTest.plan("plan-1", 0, "IN_PROGRESS")));
        try (NativeRuntime runtime = new NativeRuntime(options, () -> initial); var session = runtime.openSession(project())) {
            assertThrows(RuntimePauseException.class, () -> session.execute(request(), ignored -> {}, CancellationToken.NONE,
                    (approval, token) -> fail("An internal plan does not request workspace approval"), before));
        }
        assertEquals(1, JSON.readTree(before.latest.content()).path("harness").path("plan").path("revision").asInt());
        ScriptedModel resumed = new ScriptedModel(turn("", NativeHarnessTest.plan("plan-2", 1, "COMPLETED")), turn("Reported complete."));
        MemoryJournal after = new MemoryJournal();
        List<RuntimeEvent> events = new ArrayList<>();
        try (NativeRuntime runtime = new NativeRuntime(options, () -> resumed);
             var session = runtime.resumeSession(project(), before.latest.content())) {
            assertEquals(RunState.SUCCEEDED, session.execute(request(), events::add, CancellationToken.NONE,
                    (approval, token) -> fail("No external tool was requested"), after).state());
        }
        assertEquals(List.of("model-2", "tool-plan-2", "model-3"), after.begun);
        assertTrue(resumed.requests.getFirst().stream().anyMatch(message -> message.content().contains("Current task plan:")));
        assertEquals(2, JSON.readTree(after.latest.content()).path("harness").path("plan").path("revision").asInt());
        var plan = events.stream().map(RuntimeEvent::payload).filter(EventPayload.Artifact.class::isInstance)
                .map(EventPayload.Artifact.class::cast).filter(artifact -> artifact.name().equals("native-task-plan.json")).reduce((a, b) -> b).orElseThrow();
        assertEquals("native-harness", plan.provenance());
        assertTrue(JSON.readTree(plan.content()).path("modelReported").asBoolean());
        assertEquals("COMPLETED", JSON.readTree(plan.content()).path("steps").get(0).path("status").asText());
        var budget = events.stream().map(RuntimeEvent::payload).filter(EventPayload.Artifact.class::isInstance)
                .map(EventPayload.Artifact.class::cast).filter(artifact -> artifact.name().equals("native-context-budget.json")).reduce((a, b) -> b).orElseThrow();
        assertEquals(2, JSON.readTree(budget.content()).path("modelTurns").asInt(), "This is the snapshot before the third request");
        assertEquals(24, JSON.readTree(budget.content()).path("totalTokens").asInt());
    }

    @Test void schemaFailureRefusesWholeBatchAndFeedsACorrectedNewCallWithoutAnyEarlyWrite() throws Exception {
        Files.writeString(workspace.resolve("fixture.txt"), "confirmed fixture content");
        var write = new NativeModel.ToolCall("write", "write_file", "{\"path\":\"must-not-exist.txt\",\"content\":\"no\"}");
        ScriptedModel model = new ScriptedModel(turn("", write, badRead("bad", "one")),
                turn("", new NativeModel.ToolCall("corrected", "read_file", "{\"path\":\"fixture.txt\"}")), turn("Corrected result."));
        MemoryJournal journal = new MemoryJournal(); List<RuntimeEvent> events = new ArrayList<>();
        try (NativeRuntime runtime = new NativeRuntime(NativeHarnessTest.options(262_144), () -> model);
             var session = runtime.openSession(project())) {
            assertEquals(RunState.SUCCEEDED, session.execute(request(), events::add, CancellationToken.NONE,
                    (approval, token) -> fail("Invalid batch cannot request write approval"), journal).state());
        }
        assertFalse(Files.exists(workspace.resolve("must-not-exist.txt")));
        assertFalse(journal.begun.contains("tool-write")); assertFalse(journal.begun.contains("tool-bad"));
        assertTrue(model.requests.get(1).getLast().content().contains(NativeHarness.PREFLIGHT_REFUSAL));
        assertTrue(model.requests.get(2).getLast().content().contains("confirmed fixture content"));
        var state = JSON.readTree(journal.latest.content()).path("harness");
        assertEquals(1, state.path("attempts").asInt()); assertEquals(2, state.path("rejectedCalls").size());
        assertFalse(state.path("stopped").asBoolean());
    }

    @Test void correctionBudgetSurvivesCheckpointAndStopsAfterThreeOpportunities() throws Exception {
        var options = NativeHarnessTest.options(262_144);
        MemoryJournal before = new MemoryJournal(); before.pauseAfter = "model-1";
        ScriptedModel initial = new ScriptedModel(turn("", badRead("bad-1", "one")));
        try (NativeRuntime runtime = new NativeRuntime(options, () -> initial); var session = runtime.openSession(project())) {
            assertThrows(RuntimePauseException.class, () -> session.execute(request(), ignored -> {}, CancellationToken.NONE,
                    (approval, token) -> fail(), before));
        }
        assertEquals(1, JSON.readTree(before.latest.content()).path("harness").path("attempts").asInt());
        ScriptedModel resumed = new ScriptedModel(turn("", badRead("bad-2", "two")), turn("", badRead("bad-3", "three")),
                turn("", badRead("bad-4", "four")), turn("This request must never happen."));
        MemoryJournal after = new MemoryJournal();
        try (NativeRuntime runtime = new NativeRuntime(options, () -> resumed);
             var session = runtime.resumeSession(project(), before.latest.content())) {
            assertEquals(RunState.FAILED, session.execute(request(), ignored -> {}, CancellationToken.NONE,
                    (approval, token) -> fail(), after).state());
        }
        assertEquals(3, resumed.requests.size());
        var state = JSON.readTree(after.latest.content()).path("harness");
        assertEquals(3, state.path("attempts").asInt()); assertTrue(state.path("stopped").asBoolean());
        assertEquals("EXHAUSTED", state.path("lastKind").asText());
        assertNull(after.pending);
        assertEquals(4, JSON.readTree(after.latest.content()).path("modelTurns").asInt());
        assertEquals(48, JSON.readTree(after.latest.content()).path("totalTokens").asInt());
    }

    @Test void schemaErrorsCannotMaskWorkspaceBoundariesOrTheConfiguredCommandAllowlist() throws Exception {
        Path java = Path.of(System.getProperty("java.home"), "bin", "java").toRealPath();
        NativeOptions options = NativeHarnessTest.options(262_144, Map.of("verify", List.of(java.toString(), "-version")));
        Files.writeString(workspace.resolve("AGENTS.md"), "Reviewed immutable instructions");
        for (NativeModel.ToolCall forbidden : List.of(
                new NativeModel.ToolCall("boundary", "read_file", "{\"path\":\"../outside.txt\"}"),
                new NativeModel.ToolCall("boundary", "read_file", "{\"path\":\".git/config\",\"extra\":true}"),
                new NativeModel.ToolCall("boundary", "write_file", "{\"path\":\"AGENTS.md\",\"content\":\"changed\",\"extra\":true}"),
                new NativeModel.ToolCall("boundary", "run_command", "{\"name\":\"unconfigured\",\"extra\":true}"))) {
            ScriptedModel model = new ScriptedModel(turn("", badRead("schema-first", "one"), forbidden), turn("Must not request."));
            MemoryJournal journal = new MemoryJournal();
            try (NativeRuntime runtime = new NativeRuntime(options, () -> model); var session = runtime.openSession(project())) {
                assertThrows(RuntimeCleanupException.class, () -> session.execute(request(), ignored -> {}, CancellationToken.NONE,
                        (approval, token) -> fail("A boundary refusal cannot request approval"), journal));
            }
            assertEquals(1, model.requests.size());
            assertEquals(List.of("model-1"), journal.begun);
            assertEquals("model-1", journal.pending);
            assertEquals(0, JSON.readTree(journal.latest.content()).path("harness").path("attempts").asInt());
            assertEquals("Reviewed immutable instructions", Files.readString(workspace.resolve("AGENTS.md")));
        }
    }

    @Test void identicalFailureWithNewCallIdentityStopsInsteadOfLooping() throws Exception {
        ScriptedModel model = new ScriptedModel(turn("", badRead("first", "same")), turn("", badRead("second", "same")),
                turn("This request must never happen."));
        MemoryJournal journal = new MemoryJournal();
        try (NativeRuntime runtime = new NativeRuntime(NativeHarnessTest.options(262_144), () -> model);
             var session = runtime.openSession(project())) {
            assertEquals(RunState.FAILED, session.execute(request(), ignored -> {}, CancellationToken.NONE,
                    (approval, token) -> fail(), journal).state());
        }
        assertEquals(2, model.requests.size()); assertNull(journal.pending);
        assertEquals("REPEATED_FAILURE", JSON.readTree(journal.latest.content()).path("harness").path("lastKind").asText());
    }

    @Test void deniedOperationCannotBeResubmittedWithAnotherCallIdOrJsonFieldOrder() throws Exception {
        Files.writeString(workspace.resolve("fixture.txt"), "before");
        var first = new NativeModel.ToolCall("first", "write_file", "{\"path\":\"fixture.txt\",\"content\":\"after\"}");
        var replay = new NativeModel.ToolCall("again", "write_file", "{\"content\":\"after\",\"path\":\"fixture.txt\"}");
        ScriptedModel model = new ScriptedModel(turn("", first), turn("", replay), turn("Never requested."));
        MemoryJournal journal = new MemoryJournal(); AtomicInteger approvals = new AtomicInteger();
        try (NativeRuntime runtime = new NativeRuntime(NativeHarnessTest.options(262_144), () -> model);
             var session = runtime.openSession(project())) {
            assertEquals(RunState.FAILED, session.execute(request(), ignored -> {}, CancellationToken.NONE,
                    (approval, token) -> { approvals.incrementAndGet(); return false; }, journal).state());
        }
        assertEquals(1, approvals.get()); assertEquals("before", Files.readString(workspace.resolve("fixture.txt")));
        assertFalse(journal.begun.contains("tool-again"));
        var state = JSON.readTree(journal.latest.content()).path("harness");
        assertEquals(0, state.path("attempts").asInt()); assertEquals("DENIED_REPLAY", state.path("lastKind").asText());
    }

    @Test void unknownModelOutcomeOrMalformedWireNeverUsesAutomaticCorrection() throws Exception {
        for (String scenario : List.of("lost", "broken-json", "unknown-tool")) {
            AtomicInteger calls = new AtomicInteger(); MemoryJournal journal = new MemoryJournal();
            NativeModel model = new NativeModel() {
                @Override public Turn stream(List<Message> messages, List<ToolDefinition> tools, int completion,
                                             Consumer<String> output, CancellationToken token) {
                    calls.incrementAndGet();
                    if (scenario.equals("broken-json")) return turn("", new ToolCall("bad", "read_file", "{broken"));
                    if (scenario.equals("unknown-tool")) return turn("", new ToolCall("bad", "not_declared", "{}"));
                    throw new NativeModelException("Synthetic lost HTTP response after request transmission");
                }
                @Override public void close() { }
            };
            try (NativeRuntime runtime = new NativeRuntime(NativeHarnessTest.options(262_144), () -> model);
                 var session = runtime.openSession(project())) {
                assertThrows(RuntimeCleanupException.class, () -> session.execute(request(), ignored -> {}, CancellationToken.NONE,
                        (approval, token) -> fail(), journal));
            }
            assertEquals(1, calls.get()); assertEquals("model-1", journal.pending);
            assertEquals(0, JSON.readTree(journal.latest.content()).path("harness").path("attempts").asInt());
        }
    }

    @Test void confirmedCommandFailureRequiresFreshApprovalAndIdenticalFailureStopsFurtherRepair() throws Exception {
        Path java = Path.of(System.getProperty("java.home"), "bin", "java").toRealPath();
        var options = NativeHarnessTest.options(262_144, Map.of("verify", List.of(java.toString(), "-cp",
                System.getProperty("java.class.path"), NativeCommandFixture.class.getName(), "fail")));
        ScriptedModel model = new ScriptedModel(turn("", new NativeModel.ToolCall("first", "run_command", "{\"name\":\"verify\"}")),
                turn("", new NativeModel.ToolCall("second", "run_command", "{\"name\":\"verify\"}")), turn("Must not request."));
        MemoryJournal journal = new MemoryJournal(); AtomicInteger approvals = new AtomicInteger();
        List<RuntimeEvent> events = new ArrayList<>();
        try (NativeRuntime runtime = new NativeRuntime(options, () -> model); var session = runtime.openSession(project())) {
            assertEquals(RunState.FAILED, session.execute(request(), events::add, CancellationToken.NONE,
                    (approval, token) -> { approvals.incrementAndGet(); return true; }, journal).state());
        }
        assertEquals(2, approvals.get()); assertEquals(2, model.requests.size());
        assertEquals(2, events.stream().filter(event -> event.payload() instanceof EventPayload.RuntimeStarted).count());
        assertTrue(model.requests.get(1).getLast().content().contains("controlled-failure"));
        assertTrue(model.requests.get(1).getLast().content().contains("\"exitCode\":7"));
        assertNull(journal.pending);
        assertEquals("REPEATED_FAILURE", JSON.readTree(journal.latest.content()).path("harness").path("lastKind").asText());
    }

    @Test void stoppedCheckpointRefusesBeforeConfiguredMcpStartupOrAnotherModelRequest() throws Exception {
        Path java = Path.of(System.getProperty("java.home"), "bin", "java").toRealPath();
        McpOptions defaults = McpOptions.defaults();
        McpOptions mcp = new McpOptions(Map.of("fixture", new McpOptions.Server(List.of(java.toString(), "-cp",
                System.getProperty("java.class.path"), McpServerFixture.class.getName(), "normal"), Set.of("write_note"), Set.of())),
                defaults.requestTimeout(), defaults.maxMessageBytes(), defaults.maxTools(), defaults.maxPages(), defaults.maxOutputChars());
        NativeOptions base = NativeHarnessTest.options(262_144);
        NativeOptions options = new NativeOptions(base.enabled(), base.endpoint(), base.model(), base.apiKeyEnvironment(),
                base.allowLoopbackHttp(), base.requestTimeout(), base.runTimeout(), base.maxTurns(), base.maxToolCalls(),
                base.maxReportedTokens(), base.maxCompletionTokens(), base.maxRequestBytes(), base.maxResponseBytes(),
                base.maxOutputChars(), base.maxFileBytes(), base.commandTimeout(), base.commands(), base.maxContextBytes(), base.context(), mcp);
        NativeContext stopped = NativeContext.fresh(request().prompt(), NativeContext.binding(workspace.toRealPath(), options), options);
        stopped.mcpCatalogSha256 = "b".repeat(64);
        for (String id : List.of("bad-first", "bad-again")) {
            var call = badRead(id, "same");
            stopped.seenCallIds.add(id); stopped.modelTurns++; stopped.totalTokens += 12;
            stopped.appendModelTurn(turn("", call));
            stopped.harness.rejected(List.of(call));
            stopped.harness.failed("PREFLIGHT_REJECTED", call, "Unsupported field");
            stopped.appendToolResult(call, new NativeTools.ToolResult(NativeHarness.PREFLIGHT_REFUSAL + "Unsupported field", true, null, false));
        }
        assertTrue(stopped.harness.stopped);
        MemoryJournal journal = new MemoryJournal();
        try (NativeRuntime runtime = new NativeRuntime(options, () -> fail("A stopped lineage cannot create another model client"));
             var session = runtime.resumeSession(project(), stopped.checkpoint(1).content())) {
            assertEquals(RunState.FAILED, session.execute(request(), ignored -> {}, CancellationToken.NONE,
                    (approval, token) -> fail("A stopped lineage cannot request MCP startup approval"), journal).state());
        }
        assertTrue(journal.begun.isEmpty(), "No MCP startup, tool or model intent may be created");
        assertFalse(Files.exists(workspace.resolve("mcp.pid")), "The actual configured MCP fixture was not launched");
    }

    private SessionRequest project() {
        return new SessionRequest(new Project(UUID.randomUUID(), "Harness fixture", workspace, Instant.now()));
    }
    private static RunRequest request() { return new RunRequest(UUID.randomUUID(), "Inspect the fixture and report evidence."); }
    private static NativeModel.ToolCall badRead(String id, String marker) {
        return new NativeModel.ToolCall(id, "read_file", "{\"path\":\"fixture.txt\",\"extra\":\"" + marker + "\"}");
    }
    private static NativeModel.Turn turn(String text, NativeModel.ToolCall... calls) {
        return new NativeModel.Turn(text, List.of(calls), new NativeModel.Usage(10, 2, 12));
    }
    private static final class ScriptedModel implements NativeModel {
        final ArrayDeque<Turn> turns; final List<List<Message>> requests = new ArrayList<>();
        ScriptedModel(Turn... turns) { this.turns = new ArrayDeque<>(List.of(turns)); }
        @Override public Turn stream(List<Message> messages, List<ToolDefinition> tools, int completion,
                                     Consumer<String> output, CancellationToken token) {
            requests.add(messages); Turn turn = turns.removeFirst(); output.accept(turn.text()); return turn;
        }
        @Override public void close() { }
    }
    private static final class MemoryJournal implements RuntimeJournal {
        RuntimeCheckpoint latest; String pending; String pauseAfter; final List<String> begun = new ArrayList<>();
        @Override public void save(RuntimeCheckpoint checkpoint) { assertNull(pending); latest = checkpoint; }
        @Override public void begin(String id, String kind, String description) { assertNull(pending); pending = id; begun.add(id); }
        @Override public void complete(String id, RuntimeCheckpoint checkpoint) {
            assertEquals(id, pending); latest = checkpoint; pending = null;
            if (id.equals(pauseAfter)) throw new RuntimePauseException("Synthetic pause at durable completion");
        }
    }
}
