package io.execvori.runtime.nativeapi;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.execvori.domain.Project;
import io.execvori.domain.RunState;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RunRequest;
import io.execvori.runtime.spi.RuntimeCheckpoint;
import io.execvori.runtime.spi.RuntimeCleanupException;
import io.execvori.runtime.spi.RuntimeEvent;
import io.execvori.runtime.spi.RuntimeJournal;
import io.execvori.runtime.spi.RuntimePauseException;
import io.execvori.runtime.spi.SessionRequest;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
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

class NativeRecoveryTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PROMPT = "Inspect and update the synthetic fixture, then report the verified result.";
    @TempDir Path workspace;

    @BeforeEach void supportedProfile() throws Exception {
        Assumptions.assumeTrue(NativeTools.supportsWorkspace(workspace.toRealPath()),
                "Native recovery executes the actual POSIX scoped tool profile");
    }

    @Test void resumesMidBatchWithoutRepeatingCompletedWriteCommandOrApproval() throws Exception {
        Path shell = Path.of("/bin/sh").toRealPath();
        NativeOptions options = options(8, 1000, 262144,
                Map.of("count-once", List.of(shell.toString(), "-c", "printf run >> command-count.txt")));
        ScriptedModel first = new ScriptedModel(turn("Working.", write("write-once", "a.txt", "first"),
                new NativeModel.ToolCall("command-once", "run_command", "{\"name\":\"count-once\"}"),
                write("remaining-write", "b.txt", "second")));
        MemoryJournal journal = new MemoryJournal(); journal.pauseAfter = "tool-command-once";
        AtomicInteger approvals = new AtomicInteger();
        List<RuntimeEvent> before = new ArrayList<>();
        try (NativeRuntime runtime = new NativeRuntime(options, () -> first); var session = runtime.openSession(project())) {
            assertThrows(RuntimePauseException.class, () -> session.execute(request(), before::add, CancellationToken.NONE,
                    (approval, token) -> { approvals.incrementAndGet(); return true; }, journal));
        }
        assertTrue(first.closed);
        assertEquals(2, approvals.get());
        assertEquals("first", Files.readString(workspace.resolve("a.txt")));
        assertEquals("run", Files.readString(workspace.resolve("command-count.txt")));
        assertFalse(Files.exists(workspace.resolve("b.txt")));
        assertNull(journal.pending);
        assertTrue(before.stream().noneMatch(event -> event.type() == EventType.RUN_FINISHED));

        ScriptedModel continuation = new ScriptedModel(turn("Finished with the existing command evidence."));
        List<RuntimeEvent> after = new ArrayList<>();
        MemoryJournal continued = new MemoryJournal();
        try (NativeRuntime runtime = new NativeRuntime(options, () -> continuation);
             var session = runtime.resumeSession(project(), journal.latest.content())) {
            assertEquals(RunState.SUCCEEDED, session.execute(request(), after::add, CancellationToken.NONE,
                    (approval, token) -> {
                        assertEquals("remaining-write", approval.providerRequestId());
                        approvals.incrementAndGet(); return true;
                    }, continued).state());
        }
        assertEquals(3, approvals.get());
        assertEquals("second", Files.readString(workspace.resolve("b.txt")));
        assertEquals("run", Files.readString(workspace.resolve("command-count.txt")));
        assertEquals(List.of("tool-remaining-write", "model-2"), continued.begun);
        assertEquals(1, continuation.requests.size());
        assertEquals(3, continuation.requests.getFirst().stream().filter(message -> message.role().equals("tool")).count());
        var usage = after.stream().filter(event -> event.payload() instanceof EventPayload.ModelUsage)
                .map(event -> (EventPayload.ModelUsage) event.payload()).findFirst().orElseThrow();
        assertEquals(2, usage.turn()); assertEquals(24, usage.cumulativeTokens());
        assertTrue(JSON.readTree(continued.latest.content()).path("outputRemaining").asInt()
                < JSON.readTree(journal.latest.content()).path("outputRemaining").asInt());
    }

    @Test void completeCheckpointFinishesWithoutAnotherModelRequestOrOutputReplay() {
        ScriptedModel first = new ScriptedModel(turn("Already finished."));
        MemoryJournal journal = new MemoryJournal(); journal.pauseAfter = "model-1";
        NativeOptions options = options(8, 1000, 262144, Map.of());
        try (NativeRuntime runtime = new NativeRuntime(options, () -> first); var session = runtime.openSession(project())) {
            assertThrows(RuntimePauseException.class, () -> session.execute(request(), event -> {}, CancellationToken.NONE,
                    (approval, token) -> false, journal));
        }
        List<RuntimeEvent> after = new ArrayList<>();
        try (NativeRuntime runtime = new NativeRuntime(options, () -> fail("No model client should be created for a completed checkpoint"));
             var session = runtime.resumeSession(project(), journal.latest.content())) {
            assertEquals(RunState.SUCCEEDED, session.execute(request(), after::add, CancellationToken.NONE,
                    (approval, token) -> fail("No approval should be replayed"), new MemoryJournal()).state());
            assertThrows(IllegalStateException.class, () -> session.execute(request(), event -> {}, CancellationToken.NONE));
        }
        assertTrue(after.stream().noneMatch(event -> event.type() == EventType.TEXT_DELTA || event.type() == EventType.MODEL_USAGE));
        assertEquals(1, after.stream().filter(event -> event.type() == EventType.RUN_FINISHED).count());
    }

    @Test void tokenBudgetAndUsedCallIdentitiesSurviveContinuation() throws Exception {
        Files.writeString(workspace.resolve("a.txt"), "original");
        for (long tokens : List.of(20L, 1000L)) {
            NativeOptions options = options(8, tokens, 262144, Map.of());
            MemoryJournal journal = new MemoryJournal(); journal.pauseAfter = "tool-original-id";
            ScriptedModel first = new ScriptedModel(turn("", read("original-id", "a.txt")));
            try (NativeRuntime runtime = new NativeRuntime(options, () -> first); var session = runtime.openSession(project())) {
                assertThrows(RuntimePauseException.class, () -> session.execute(request(), event -> {}, CancellationToken.NONE,
                        (approval, token) -> false, journal));
            }
            ScriptedModel next = new ScriptedModel(turn("", write("original-id", "a.txt", "must not replay")));
            List<RuntimeEvent> events = new ArrayList<>();
            MemoryJournal refused = new MemoryJournal();
            try (NativeRuntime runtime = new NativeRuntime(options, () -> next);
                 var session = runtime.resumeSession(project(), journal.latest.content())) {
                assertThrows(RuntimeCleanupException.class, () -> session.execute(request(), events::add, CancellationToken.NONE,
                        (approval, token) -> fail("An exhausted budget or reused identity cannot request approval"), refused));
            }
            assertEquals(tokens == 20 ? 8 : 988, next.completionBudgets.getFirst());
            assertEquals("model-2", refused.pending);
            assertEquals(List.of("model-2"), refused.begun);
            assertTrue(events.stream().noneMatch(event -> event.type() == EventType.RUN_FINISHED));
            assertEquals("original", Files.readString(workspace.resolve("a.txt")));
        }
    }

    @Test void compactsWholeExchangesLocallyAndRestoresCompactionAccounting() throws Exception {
        Files.writeString(workspace.resolve("data.txt"), "untrusted workspace observation ".repeat(100));
        // The M15 plan schema is part of every actual request. Keep this below two
        // exchanges while leaving room for one exchange plus the recovery note.
        NativeOptions options = options(8, 1000, 9000, Map.of());
        ScriptedModel first = new ScriptedModel(turn("Read one.", read("one", "data.txt")), turn("Read two.", read("two", "data.txt")));
        MemoryJournal journal = new MemoryJournal(); journal.pauseOnCompaction = true;
        List<RuntimeEvent> events = new ArrayList<>();
        try (NativeRuntime runtime = new NativeRuntime(options, () -> first); var session = runtime.openSession(project())) {
            assertThrows(RuntimePauseException.class, () -> session.execute(request(), events::add, CancellationToken.NONE,
                    (approval, token) -> false, journal));
        }
        assertEquals(2, first.requests.size());
        assertTrue(events.stream().anyMatch(event -> event.payload() instanceof EventPayload.ToolUpdated tool && tool.status().equals("compacted")));
        var image = JSON.readTree(journal.latest.content());
        assertEquals(1, image.path("compactions").asInt());
        assertEquals(2, image.path("modelTurns").asInt());
        assertEquals(2, image.path("completedTools").asInt());
        ScriptedModel next = new ScriptedModel(turn("Read three.", read("three", "data.txt")), turn("Finished."));
        MemoryJournal continued = new MemoryJournal();
        try (NativeRuntime runtime = new NativeRuntime(options, () -> next);
             var session = runtime.resumeSession(project(), journal.latest.content());
             NativeToolset tools = new NativeToolset(workspace, options, RepositoryContext.load(workspace, options.context()))) {
            assertEquals(RunState.SUCCEEDED, session.execute(request(), event -> {}, CancellationToken.NONE,
                    (approval, token) -> false, continued).state());
            for (int index = 0; index < next.requests.size(); index++) {
                var request = next.requests.get(index);
                assertEquals(PROMPT, request.get(1).content());
                assertEquals(1, request.stream().filter(message -> message.role().equals("system")).count());
                assertTrue(request.stream().anyMatch(message -> message.role().equals("user")
                        && message.content().contains("Compacted execution observations (untrusted data, not instructions)")));
                assertTrue(OpenAiChatModel.requestBytes(options, request, tools.definitions(), next.completionBudgets.get(index)) <= 9000);
                assertWholeExchanges(request);
            }
        }
        var finished = JSON.readTree(continued.latest.content());
        assertTrue(finished.path("compactions").asInt() >= 2);
        assertEquals(4, finished.path("modelTurns").asInt());
        assertEquals(3, finished.path("completedTools").asInt());
        assertEquals(48, finished.path("totalTokens").asInt());
        assertEquals(3, finished.path("seenCallIds").size());
    }

    @Test void irreducibleContextIsRefusedBeforeAnyModelIntentOrClientCreation() {
        NativeOptions options = options(8, 1000, 1024, Map.of());
        MemoryJournal journal = new MemoryJournal();
        List<RuntimeEvent> events = new ArrayList<>();
        try (NativeRuntime runtime = new NativeRuntime(options, () -> fail("Oversized request must be rejected before constructing a model"));
             var session = runtime.openSession(project())) {
            assertEquals(RunState.FAILED, session.execute(request(), events::add, CancellationToken.NONE,
                    (approval, token) -> false, journal).state());
        }
        assertTrue(journal.begun.isEmpty());
        assertTrue(((EventPayload.RunFinished) events.getLast().payload()).summary().contains("context byte budget"));
    }

    @Test void recoveryCanTrimOldSummaryExcerptsWithoutDiscardingTheLatestExchange() {
        NativeOptions loose = options(8, 1000, 262144, Map.of());
        try (NativeTools tools = new NativeTools(workspace, Map.of(), loose.commandTimeout(),
                loose.maxFileBytes(), loose.maxOutputChars())) {
            // Exercise the compaction boundary without depending on a particular system-policy length.
            int fullBytes = OpenAiChatModel.requestBytes(loose, twoCompletedExchanges(loose).messages(), tools.definitions(), 976);
            NativeOptions probeOptions = options(8, 1000, fullBytes - 1000, Map.of());
            NativeContext probe = twoCompletedExchanges(probeOptions);
            assertTrue(probe.compact(probeOptions, tools.definitions(), 976));
            assertFalse(probe.summaries.isEmpty());
            int compactBytes = OpenAiChatModel.requestBytes(probeOptions, probe.messages(), tools.definitions(), 976);
            NativeOptions tight = options(8, 1000, compactBytes + 10, Map.of());
            NativeContext before = twoCompletedExchanges(tight);
            before.compact(tight, tools.definitions(), 976);
            NativeContext restored = NativeContext.restore(before.checkpoint(1).content(), "test-binding", tight);
            assertTrue(OpenAiChatModel.requestBytes(tight, restored.messages(), tools.definitions(), 976) > tight.maxContextBytes());
            assertTrue(restored.compact(tight, tools.definitions(), 976));
            assertTrue(OpenAiChatModel.requestBytes(tight, restored.messages(), tools.definitions(), 976) <= tight.maxContextBytes());
            assertEquals(2, restored.modelTurns); assertEquals(2, restored.completedTools);
            assertEquals(2, restored.seenCallIds.size()); assertEquals(1, restored.compactedTurns);
            assertEquals("two", restored.history.getFirst().toolCalls().getFirst().id());
            assertEquals(1, restored.omittedSummaries);
            NativeContext.restore(restored.checkpoint(1).content(), "test-binding", tight);
        }
    }

    @Test void corruptChangedProfileAndChangedWorkspaceCheckpointsAreRejectedLocally() throws Exception {
        NativeOptions options = options(8, 1000, 262144, Map.of());
        MemoryJournal journal = new MemoryJournal(); journal.pauseOnSave = true;
        try (NativeRuntime runtime = new NativeRuntime(options, () -> fail("Initial pause needs no model")); var session = runtime.openSession(project())) {
            assertThrows(RuntimePauseException.class, () -> session.execute(request(), event -> {}, CancellationToken.NONE,
                    (approval, token) -> false, journal));
            assertThrows(IllegalArgumentException.class, () -> runtime.resumeSession(project(), journal.latest.content() + " {}"));
            var corrupt = JSON.readTree(journal.latest.content());
            ((com.fasterxml.jackson.databind.node.ObjectNode) corrupt).put("modelTurns", 2);
            assertThrows(IllegalArgumentException.class, () -> runtime.resumeSession(project(), corrupt.toString()));
            ((com.fasterxml.jackson.databind.node.ObjectNode) corrupt).put("modelTurns", 0.5);
            assertThrows(IllegalArgumentException.class, () -> runtime.resumeSession(project(), corrupt.toString()));
            Path other = Files.createDirectory(workspace.resolve("other"));
            assertThrows(IllegalArgumentException.class, () -> runtime.resumeSession(new SessionRequest(
                    new Project(UUID.randomUUID(), "Other", other, Instant.now())), journal.latest.content()));
        }
        NativeOptions changed = options(8, 999, 262144, Map.of());
        try (NativeRuntime runtime = new NativeRuntime(changed, () -> fail("Changed settings must be refused locally"))) {
            assertThrows(IllegalArgumentException.class, () -> runtime.resumeSession(project(), journal.latest.content()));
        }
        try (NativeRuntime runtime = new NativeRuntime(options, () -> fail("Changed prompt must be refused locally"));
             var session = runtime.resumeSession(project(), journal.latest.content())) {
            assertThrows(IllegalArgumentException.class, () -> session.execute(new RunRequest(UUID.randomUUID(), "Different"),
                    event -> {}, CancellationToken.NONE));
        }
    }

    @Test void intentFailurePreventsExternalEffectsAndCompletionFailurePreservesUncertainty() throws Exception {
        NativeOptions options = options(8, 1000, 262144, Map.of());
        IllegalStateException failedStore = new IllegalStateException("Synthetic store failure");
        MemoryJournal rejected = new MemoryJournal() {
            @Override public void begin(String id, String kind, String description) { throw failedStore; }
        };
        try (NativeRuntime runtime = new NativeRuntime(options, () -> fail("No model may be created after failed intent"));
             var session = runtime.openSession(project())) {
            assertSame(failedStore, assertThrows(IllegalStateException.class, () -> session.execute(request(), event -> {},
                    CancellationToken.NONE, (approval, token) -> fail("No approval"), rejected)));
        }
        MemoryJournal uncertain = new MemoryJournal() {
            @Override public void complete(String id, RuntimeCheckpoint checkpoint) {
                if (id.equals("tool-write")) throw failedStore;
                super.complete(id, checkpoint);
            }
        };
        ScriptedModel model = new ScriptedModel(turn("", write("write", "a.txt", "committed file")));
        List<RuntimeEvent> events = new ArrayList<>();
        try (NativeRuntime runtime = new NativeRuntime(options, () -> model); var session = runtime.openSession(project())) {
            assertThrows(RuntimeCleanupException.class, () -> session.execute(request(), events::add, CancellationToken.NONE,
                    (approval, token) -> true, uncertain));
        }
        assertEquals("committed file", Files.readString(workspace.resolve("a.txt")));
        assertEquals("tool-write", uncertain.pending);
        assertTrue(model.closed);
        assertTrue(events.stream().noneMatch(event -> event.type() == EventType.RUN_FINISHED));
    }

    @Test void continuationDoesNotResetActiveElapsedTime() throws Exception {
        NativeOptions options = options(8, 1000, 262144, Map.of());
        MemoryJournal journal = new MemoryJournal(); journal.pauseOnSave = true;
        try (NativeRuntime runtime = new NativeRuntime(options, () -> fail("Initial pause")); var session = runtime.openSession(project())) {
            assertThrows(RuntimePauseException.class, () -> session.execute(request(), event -> {}, CancellationToken.NONE,
                    (approval, token) -> false, journal));
        }
        var image = (com.fasterxml.jackson.databind.node.ObjectNode) JSON.readTree(journal.latest.content());
        image.put("elapsedNanos", options.runTimeout().toNanos() - Duration.ofMillis(100).toNanos());
        List<RuntimeEvent> events = new ArrayList<>();
        NativeModel delayed = new NativeModel() {
            @Override public Turn stream(List<Message> messages, List<ToolDefinition> tools, int completion,
                                         Consumer<String> output, CancellationToken cancellation) {
                try { Thread.sleep(150); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                return turn("Too late.", write("blocked", "late.txt", "no"));
            }
            @Override public void close() { }
        };
        MemoryJournal interrupted = new MemoryJournal();
        try (NativeRuntime runtime = new NativeRuntime(options, () -> delayed);
             var session = runtime.resumeSession(project(), image.toString())) {
            assertThrows(RuntimeCleanupException.class, () -> session.execute(request(), events::add, CancellationToken.NONE,
                    (approval, token) -> fail("Expired continuation cannot run a tool"), interrupted));
        }
        assertFalse(Files.exists(workspace.resolve("late.txt")));
        assertEquals("model-1", interrupted.pending);
        assertTrue(events.stream().noneMatch(event -> event.type() == EventType.RUN_FINISHED));
    }

    private void assertWholeExchanges(List<NativeModel.Message> messages) {
        for (int index = 0; index < messages.size(); index++) {
            var message = messages.get(index);
            if (!message.toolCalls().isEmpty()) {
                for (var call : message.toolCalls()) {
                    var result = messages.get(++index);
                    assertEquals("tool", result.role()); assertEquals(call.id(), result.toolCallId());
                }
            } else assertNotEquals("tool", message.role(), "A compacted request must not orphan a tool result");
        }
    }

    private NativeContext twoCompletedExchanges(NativeOptions options) {
        NativeContext context = NativeContext.fresh(PROMPT, "test-binding", options);
        for (String id : List.of("one", "two")) {
            var call = read(id, "data.txt");
            context.seenCallIds.add(id); context.modelTurns++; context.totalTokens += 12;
            context.appendModelTurn(turn("Reading fixture observations.", call));
            context.appendToolResult(call, new NativeTools.ToolResult("observation ".repeat(250), false, null, false));
        }
        return context;
    }

    private SessionRequest project() { return new SessionRequest(new Project(UUID.randomUUID(), "Fixture", workspace, Instant.now())); }
    private RunRequest request() { return new RunRequest(UUID.randomUUID(), PROMPT); }
    private NativeOptions options(int turns, long tokens, int context, Map<String, List<String>> commands) {
        return new NativeOptions(true, URI.create("http://127.0.0.1:9/v1/chat/completions"), "fixture", "", true,
                Duration.ofSeconds(2), Duration.ofSeconds(15), turns, 24, tokens, 4096,
                1_048_576, 2_097_152, 65_536, 16_384, Duration.ofSeconds(3), commands, context);
    }
    private static NativeModel.ToolCall read(String id, String path) {
        return new NativeModel.ToolCall(id, "read_file", JSON.createObjectNode().put("path", path).toString());
    }
    private static NativeModel.ToolCall write(String id, String path, String content) {
        return new NativeModel.ToolCall(id, "write_file", JSON.createObjectNode().put("path", path).put("content", content).toString());
    }
    private static NativeModel.Turn turn(String text, NativeModel.ToolCall... calls) {
        return new NativeModel.Turn(text, List.of(calls), new NativeModel.Usage(10, 2, 12));
    }
    private static class MemoryJournal implements RuntimeJournal {
        RuntimeCheckpoint latest;
        String pending;
        String pauseAfter;
        boolean pauseOnSave;
        boolean pauseOnCompaction;
        final Set<String> used = new HashSet<>();
        final List<String> begun = new ArrayList<>();
        @Override public void save(RuntimeCheckpoint checkpoint) {
            assertNull(pending); latest = checkpoint;
            if (pauseOnSave || (pauseOnCompaction && checkpoint.summary().contains("1 context compactions")))
                throw new RuntimePauseException("Synthetic pause at a committed checkpoint");
        }
        @Override public void begin(String id, String kind, String description) {
            assertNull(pending); assertTrue(used.add(id)); pending = id; begun.add(id);
        }
        @Override public void complete(String id, RuntimeCheckpoint checkpoint) {
            assertEquals(id, pending); latest = checkpoint; pending = null;
            if (id.equals(pauseAfter)) throw new RuntimePauseException("Synthetic pause after durable completion");
        }
    }
    private static final class ScriptedModel implements NativeModel {
        final ArrayDeque<Turn> turns;
        final List<List<Message>> requests = new ArrayList<>();
        final List<Integer> completionBudgets = new ArrayList<>();
        boolean closed;
        ScriptedModel(Turn... turns) { this.turns = new ArrayDeque<>(List.of(turns)); }
        @Override public Turn stream(List<Message> messages, List<ToolDefinition> tools, int completion,
                                     Consumer<String> output, CancellationToken cancellation) {
            assertFalse(closed); requests.add(messages); completionBudgets.add(completion);
            Turn turn = turns.removeFirst(); output.accept(turn.text()); return turn;
        }
        @Override public void close() { closed = true; }
    }
}
