package io.execvori.runtime.nativeapi;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.execvori.domain.Project;
import io.execvori.domain.RunState;
import io.execvori.runtime.spi.CancellationSource;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RunRequest;
import io.execvori.runtime.spi.RuntimeEvent;
import io.execvori.runtime.spi.SessionRequest;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.io.TempDir;

class NativeRuntimeTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path workspace;

    @BeforeEach void requireSupportedFileProfile() throws Exception {
        Assumptions.assumeTrue(NativeTools.supportsWorkspace(workspace.toRealPath()),
                "Native file execution requires POSIX link counts and SecureDirectoryStream");
    }

    @Test void reviewedFileLoopFeedsTypedResultsAndAccountsUsageWithoutInventingProviderPid() throws Exception {
        Files.writeString(workspace.resolve("sample.txt"), "before\n");
        ScriptedModel model = new ScriptedModel(
                turn("Inspecting. ", new NativeModel.ToolCall("read-1", "read_file", "{\"path\":\"sample.txt\"}")),
                turn("Applying. ", write("write-1", "sample.txt", "after\n")), turn("Finished."));
        List<RuntimeEvent> events = new ArrayList<>();
        AtomicInteger approvals = new AtomicInteger();
        try (NativeRuntime runtime = runtime(options(8, 24, 100_000), model);
             var session = runtime.openSession(project())) {
            var result = session.execute(request(), events::add, CancellationToken.NONE, (approval, token) -> {
                assertEquals("before\n", read("sample.txt"));
                assertTrue(approval.description().contains("before"));
                assertTrue(approval.description().contains("after"));
                approvals.incrementAndGet();
                return true;
            });
            assertEquals(RunState.SUCCEEDED, result.state());
        }
        assertEquals("after\n", Files.readString(workspace.resolve("sample.txt")));
        assertEquals(1, approvals.get());
        assertEquals(3, model.requests.size());
        assertEquals("tool", model.requests.get(1).getLast().role());
        assertEquals("read-1", model.requests.get(1).getLast().toolCallId());
        assertTrue(model.requests.get(1).getLast().content().contains("before"));
        assertTrue(events.stream().noneMatch(event -> event.type() == EventType.RUNTIME_STARTED));
        var usage = events.stream().filter(event -> event.type() == EventType.MODEL_USAGE)
                .map(event -> (EventPayload.ModelUsage) event.payload()).toList();
        assertEquals(List.of(1, 2, 3), usage.stream().map(EventPayload.ModelUsage::turn).toList());
        assertEquals(36, usage.getLast().cumulativeTokens());
        assertTrue(events.stream().anyMatch(event -> event.type() == EventType.ARTIFACT));
        assertTrue(model.closed);
        assertEquals(java.util.stream.LongStream.rangeClosed(1, events.size()).boxed().toList(),
                events.stream().map(RuntimeEvent::sequence).toList());
    }

    @Test void deniedWriteReturnsARefusalAndCannotChangeTheWorkspace() throws Exception {
        Files.writeString(workspace.resolve("sample.txt"), "original");
        ScriptedModel model = new ScriptedModel(turn("", write("denied", "sample.txt", "changed")), turn("Change declined."));
        List<RuntimeEvent> events = new ArrayList<>();
        try (NativeRuntime runtime = runtime(options(8, 24, 1000), model); var session = runtime.openSession(project())) {
            assertEquals(RunState.SUCCEEDED, session.execute(request(), events::add, CancellationToken.NONE,
                    (approval, token) -> false).state());
        }
        assertEquals("original", read("sample.txt"));
        assertTrue(events.stream().anyMatch(event -> event.payload() instanceof EventPayload.ToolUpdated tool
                && tool.itemId().equals("denied") && tool.status().equals("failed")));
        assertEquals("denied", model.requests.getLast().getLast().toolCallId());
        assertTrue(JSON.readTree(model.requests.getLast().getLast().content()).path("error").asBoolean());
    }

    @Test void allBatchShapesAreCheckedBeforeTheFirstWrite() {
        ScriptedModel model = new ScriptedModel(turn("", write("first", "new.txt", "must not happen"),
                new NativeModel.ToolCall("second", "read_file", "{\"path\":\"x\",\"extra\":true}")));
        AtomicInteger approvals = new AtomicInteger();
        try (NativeRuntime runtime = runtime(options(8, 24, 1000), model); var session = runtime.openSession(project())) {
            assertEquals(RunState.FAILED, session.execute(request(), event -> {}, CancellationToken.NONE,
                    (approval, token) -> { approvals.incrementAndGet(); return true; }).state());
        }
        assertEquals(0, approvals.get());
        assertFalse(Files.exists(workspace.resolve("new.txt")));
    }

    @Test void reportedTokenOverflowPreventsTheWholeProposedBatch() {
        ScriptedModel model = new ScriptedModel(turn("", write("blocked", "new.txt", "blocked")));
        List<RuntimeEvent> events = new ArrayList<>();
        try (NativeRuntime runtime = runtime(options(8, 24, 11), model); var session = runtime.openSession(project())) {
            assertEquals(RunState.FAILED, session.execute(request(), events::add, CancellationToken.NONE,
                    (approval, token) -> fail("A token-exhausted response must not request approval")).state());
        }
        assertEquals(List.of(11), model.completionBudgets);
        assertFalse(Files.exists(workspace.resolve("new.txt")));
        assertTrue(events.stream().anyMatch(event -> event.type() == EventType.MODEL_USAGE));
    }

    @Test void finalTurnAndToolCountBudgetsPreventSideEffects() {
        for (NativeOptions budget : List.of(options(1, 24, 1000), options(8, 1, 1000), options(8, 24, 12))) {
            ScriptedModel model = new ScriptedModel(turn("", write("one", "a.txt", "a"), write("two", "b.txt", "b")));
            try (NativeRuntime runtime = runtime(budget, model); var session = runtime.openSession(project())) {
                assertEquals(RunState.FAILED, session.execute(request(), event -> {}, CancellationToken.NONE,
                        (approval, token) -> fail("An unaffordable tool batch must not request approval")).state());
            }
        }
        assertFalse(Files.exists(workspace.resolve("a.txt")));
    }

    @Test void callIdsCannotBeReplayedOnLaterModelTurns() {
        ScriptedModel model = new ScriptedModel(turn("", write("same", "a.txt", "first")),
                turn("", write("same", "a.txt", "replayed")));
        AtomicInteger approvals = new AtomicInteger();
        try (NativeRuntime runtime = runtime(options(8, 24, 1000), model); var session = runtime.openSession(project())) {
            assertEquals(RunState.FAILED, session.execute(request(), event -> {}, CancellationToken.NONE,
                    (approval, token) -> { approvals.incrementAndGet(); return true; }).state());
        }
        assertEquals(1, approvals.get());
        assertEquals("first", read("a.txt"));
    }

    @Test void cancellationDuringApprovalDoesNotWriteOrRequestAnotherModelTurn() {
        CancellationSource cancel = new CancellationSource();
        ScriptedModel model = new ScriptedModel(turn("", write("pending", "a.txt", "no")));
        try (NativeRuntime runtime = runtime(options(8, 24, 1000), model); var session = runtime.openSession(project())) {
            assertEquals(RunState.CANCELED, session.execute(request(), event -> {}, cancel,
                    (approval, token) -> { cancel.cancel(); return true; }).state());
        }
        assertFalse(Files.exists(workspace.resolve("a.txt")));
        assertEquals(1, model.requests.size());
        assertTrue(model.closed);
    }

    @Test void observerFailureClosesResourcesAndNeverPublishesSuccess() {
        ScriptedModel model = new ScriptedModel(turn("hello"));
        IllegalStateException expected = new IllegalStateException("event store rejected");
        List<RuntimeEvent> retained = new ArrayList<>();
        try (NativeRuntime runtime = runtime(options(8, 24, 1000), model); var session = runtime.openSession(project())) {
            var observed = assertThrows(IllegalStateException.class, () -> session.execute(request(), event -> {
                if (event.type() == EventType.TEXT_DELTA) throw expected;
                retained.add(event);
            }, CancellationToken.NONE));
            assertSame(expected, observed);
        }
        assertTrue(model.closed);
        assertTrue(retained.stream().noneMatch(event -> event.type() == EventType.RUN_FINISHED));
    }

    @Test void outputExhaustionClosesTheModelAndNeverRunsProposedTools() {
        ScriptedModel model = new ScriptedModel(turn("x".repeat(70_000), write("blocked", "a.txt", "no")));
        try (NativeRuntime runtime = runtime(options(8, 24, 1000), model); var session = runtime.openSession(project())) {
            assertEquals(RunState.FAILED, session.execute(request(), event -> {}, CancellationToken.NONE).state());
        }
        assertTrue(model.closed);
        assertFalse(Files.exists(workspace.resolve("a.txt")));
    }

    private NativeRuntime runtime(NativeOptions options, ScriptedModel model) { return new NativeRuntime(options, () -> model); }
    private SessionRequest project() { return new SessionRequest(new Project(UUID.randomUUID(), "Fixture", workspace, Instant.now())); }
    private RunRequest request() { return new RunRequest(UUID.randomUUID(), "Change the synthetic fixture and report what happened."); }
    private String read(String path) {
        try { return Files.readString(workspace.resolve(path)); } catch (Exception error) { throw new AssertionError(error); }
    }
    static NativeOptions options(int turns, int calls, long tokens) {
        return new NativeOptions(true, URI.create("http://127.0.0.1:9/v1/chat/completions"), "fixture", "", true,
                Duration.ofSeconds(2), Duration.ofSeconds(15), turns, calls, tokens, 4096,
                1_048_576, 2_097_152, 65_536, 16_384, Duration.ofSeconds(3), Map.of());
    }
    private static NativeModel.ToolCall write(String id, String path, String content) {
        return new NativeModel.ToolCall(id, "write_file", JSON.createObjectNode().put("path", path).put("content", content).toString());
    }
    private static NativeModel.Turn turn(String text, NativeModel.ToolCall... calls) {
        return new NativeModel.Turn(text, List.of(calls), new NativeModel.Usage(10, 2, 12));
    }
    private static final class ScriptedModel implements NativeModel {
        final ArrayDeque<Turn> turns;
        final List<List<Message>> requests = new ArrayList<>();
        final List<Integer> completionBudgets = new ArrayList<>();
        boolean closed;
        ScriptedModel(Turn... turns) { this.turns = new ArrayDeque<>(List.of(turns)); }
        @Override public Turn stream(List<Message> messages, List<ToolDefinition> tools, int completion,
                                     Consumer<String> output, CancellationToken cancellation) {
            assertFalse(closed);
            requests.add(messages);
            completionBudgets.add(completion);
            Turn turn = turns.removeFirst();
            output.accept(turn.text());
            return turn;
        }
        @Override public void close() { closed = true; }
    }
}
