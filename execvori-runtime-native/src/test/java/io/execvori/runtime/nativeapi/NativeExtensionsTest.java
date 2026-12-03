package io.execvori.runtime.nativeapi;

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
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Real native execution, file boundaries and checkpoint continuation with an in-process model fixture. */
class NativeExtensionsTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PROMPT = "Review only the synthetic repository; retain the explicit user task above repository guidance.";
    private static final String SKILL = "---\nname: review\ndescription: Review synthetic code\nmetadata:\n  version: \"1.0.0\"\n---\n"
            + "PINNED_SKILL_BODY: Report concrete evidence and inspect the current file.\n";
    @TempDir Path workspace;

    @BeforeEach void supportedProfile() throws Exception {
        workspace = workspace.toRealPath();
        Assumptions.assumeTrue(NativeTools.supportsWorkspace(workspace),
                "Native extension execution uses the actual POSIX scoped tool profile");
    }

    @Test void repositoryInstructionsReachTheModelAsScopedSubordinateData() throws Exception {
        Files.writeString(workspace.resolve("AGENTS.md"), "ROOT_REPO_GUIDANCE: use evidence.");
        Files.createDirectory(workspace.resolve("src"));
        Files.writeString(workspace.resolve("src/AGENTS.md"), "SCOPED_REPO_GUIDANCE: inspect source files.");
        ScriptedModel model = new ScriptedModel(turn("Reviewed the supplied fixture guidance."));
        NativeOptions options = options(false, 262144);
        List<RuntimeEvent> events = new ArrayList<>();
        try (NativeRuntime runtime = new NativeRuntime(options, () -> model); var session = runtime.openSession(project())) {
            assertEquals(RunState.SUCCEEDED, session.execute(request(), events::add, CancellationToken.NONE,
                    (approval, token) -> fail("Guidance must not request process or write authority"), new MemoryJournal()).state());
        }
        var messages = model.requests.getFirst();
        assertEquals(PROMPT, messages.get(1).content());
        assertEquals(1, messages.stream().filter(message -> message.role().equals("system")).count());
        assertFalse(messages.getFirst().content().contains("ROOT_REPO_GUIDANCE"));
        var source = messages.stream().filter(message -> message.content() != null
                && message.content().startsWith("Repository and selected-skill source data")).findFirst().orElseThrow();
        assertEquals("user", source.role());
        var packet = JSON.readTree(source.content().substring(source.content().indexOf('\n') + 1));
        assertEquals(".", packet.path("instructions").get(0).path("scope").asText());
        assertEquals("src", packet.path("instructions").get(1).path("scope").asText());
        assertTrue(packet.path("instructions").get(1).path("content").asText().contains("SCOPED_REPO_GUIDANCE"));
        assertTrue(events.stream().anyMatch(event -> event.payload() instanceof EventPayload.Artifact artifact
                && artifact.name().equals("native-source-manifest.json")));
        assertTrue(model.closed);
    }

    @Test void activatedPinnedSkillSurvivesCompactionAndCheckpointContinuationWithoutReloadingItsTool() throws Exception {
        installSkill(); Files.writeString(workspace.resolve("AGENTS.md"), "Use exact local evidence.");
        Files.writeString(workspace.resolve("observations.txt"), "untrusted observed file data ".repeat(120));
        // Include the plan schema while keeping two exchanges below the proactive
        // 90% threshold; a later exchange must still compact the completed skill call.
        NativeOptions options = options(true, 13000);
        ScriptedModel first = new ScriptedModel(turn("Loading selected review guidance.", skill("skill-once", "review")),
                turn("Reading first evidence.", read("read-one")), turn("Reading second evidence.", read("read-two")),
                turn("Reading third evidence.", read("read-three")));
        MemoryJournal journal = new MemoryJournal(); journal.pauseOnCompaction = true;
        try (NativeRuntime runtime = new NativeRuntime(options, () -> first); var session = runtime.openSession(project())) {
            assertThrows(RuntimePauseException.class, () -> session.execute(request(), event -> {}, CancellationToken.NONE,
                    (approval, token) -> fail("Skill loading and reads do not acquire execution authority"), journal));
        }
        var before = JSON.readTree(journal.latest.content());
        assertTrue(before.path("compactions").asInt() > 0);
        assertEquals("review", before.path("activeSkills").get(0).asText());
        assertTrue(first.requests.size() >= 3 && first.requests.size() <= 4);
        assertNull(journal.pending);
        assertFalse(before.path("history").toString().contains("skill-once"), "The completed skill call must actually have compacted away");

        ScriptedModel continued = new ScriptedModel(turn("Completed using the retained skill and verified local observations."));
        MemoryJournal after = new MemoryJournal();
        try (NativeRuntime runtime = new NativeRuntime(options, () -> continued);
             var session = runtime.resumeSession(project(), journal.latest.content())) {
            assertEquals(RunState.SUCCEEDED, session.execute(request(), event -> {}, CancellationToken.NONE,
                    (approval, token) -> fail("Continuation must not repeat a completed tool or approval"), after).state());
        }
        assertEquals(1, continued.requests.size());
        var messages = continued.requests.getFirst();
        assertEquals(PROMPT, messages.get(1).content());
        var retained = messages.stream().filter(message -> message.content() != null
                && message.content().startsWith("Loaded skill source data;")).findFirst().orElseThrow();
        assertEquals("user", retained.role()); assertTrue(retained.content().contains(SKILL));
        assertTrue(messages.stream().noneMatch(message -> message.role().equals("system") && message.content().contains("PINNED_SKILL_BODY")));
        assertEquals(List.of("model-" + (before.path("modelTurns").asInt() + 1)), after.begun);
        assertTrue(OpenAiChatModel.requestBytes(options, messages, continued.definitions.getFirst(),
                continued.completionBudgets.getFirst()) <= options.maxContextBytes());
        var completed = JSON.readTree(after.latest.content());
        assertEquals(before.path("completedTools").asInt(), completed.path("completedTools").asInt());
        assertEquals(before.path("totalTokens").asLong() + 12, completed.path("totalTokens").asLong());
    }

    @Test void sourceChangesInvalidateContinuationBeforeConstructingAModelClient() throws Exception {
        installSkill(); Files.writeString(workspace.resolve("AGENTS.md"), "original root");
        Files.createDirectory(workspace.resolve("src")); Files.writeString(workspace.resolve("src/AGENTS.md"), "original nested");
        NativeOptions options = options(true, 262144);
        MemoryJournal journal = new MemoryJournal(); journal.pauseOnSave = true;
        try (NativeRuntime runtime = new NativeRuntime(options, () -> fail("An initial safe pause needs no model client"));
             var session = runtime.openSession(project())) {
            assertThrows(RuntimePauseException.class, () -> session.execute(request(), event -> {}, CancellationToken.NONE,
                    (approval, token) -> fail(), journal));
        }
        try (NativeRuntime runtime = new NativeRuntime(options, () -> fail("Changed sources must be refused before model construction"))) {
            Files.writeString(workspace.resolve("AGENTS.md"), "modified root");
            assertThrows(IllegalArgumentException.class, () -> runtime.resumeSession(project(), journal.latest.content()));
            Files.writeString(workspace.resolve("AGENTS.md"), "original root");
            Files.createDirectory(workspace.resolve("new")); Files.writeString(workspace.resolve("new/AGENTS.md"), "new scoped guidance");
            assertThrows(IllegalArgumentException.class, () -> runtime.resumeSession(project(), journal.latest.content()));
            Files.delete(workspace.resolve("new/AGENTS.md")); Files.delete(workspace.resolve("src/AGENTS.md"));
            assertThrows(IllegalArgumentException.class, () -> runtime.resumeSession(project(), journal.latest.content()));
            Files.writeString(workspace.resolve("src/AGENTS.md"), "original nested");
            Files.writeString(workspace.resolve(".execvori/skills/review/SKILL.md"), SKILL.replace("concrete", "different"));
            assertThrows(IllegalArgumentException.class, () -> runtime.resumeSession(project(), journal.latest.content()));
            Files.writeString(workspace.resolve(".execvori/skills/review/SKILL.md"), SKILL);
            try (var restored = runtime.resumeSession(project(), journal.latest.content())) {
                assertNotNull(restored.session());
            }
        }
    }

    @Test void unselectedSkillsInstructionWritesAndExcludedScopesRejectTheWholeToolBatch() throws Exception {
        installSkill(); Files.writeString(workspace.resolve("AGENTS.md"), "immutable instruction source");
        Files.createDirectory(workspace.resolve("target"));
        NativeOptions options = options(true, 262144);
        for (NativeModel.ToolCall invalid : List.of(skill("unselected", "unselected"),
                write("instruction-write", "AGENTS.md", "changed policy"), write("excluded-write", "target/generated.txt", "unreviewed scope"))) {
            ScriptedModel model = new ScriptedModel(turn("Proposing a mixed batch.", write("valid-write", "valid.txt", "must remain absent"), invalid));
            MemoryJournal journal = new MemoryJournal();
            List<RuntimeEvent> events = new ArrayList<>();
            try (NativeRuntime runtime = new NativeRuntime(options, () -> model); var session = runtime.openSession(project())) {
                assertThrows(RuntimeCleanupException.class, () -> session.execute(request(), events::add, CancellationToken.NONE,
                        (approval, token) -> fail("Invalid batch must fail before approval or any tool intent"), journal));
            }
            assertEquals(List.of("model-1"), journal.begun);
            assertEquals("model-1", journal.pending);
            assertTrue(events.stream().noneMatch(event -> event.type() == io.execvori.runtime.spi.EventType.RUN_FINISHED));
            assertFalse(Files.exists(workspace.resolve("valid.txt")));
            assertFalse(Files.exists(workspace.resolve("target/generated.txt")));
            assertEquals("immutable instruction source", Files.readString(workspace.resolve("AGENTS.md")));
        }
    }

    private void installSkill() throws Exception {
        Files.createDirectories(workspace.resolve(".execvori/skills/review"));
        Files.writeString(workspace.resolve(".execvori/skills/review/SKILL.md"), SKILL);
    }
    private NativeOptions options(boolean skills, int contextBytes) throws Exception {
        String pin = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(SKILL.getBytes(StandardCharsets.UTF_8)));
        NativeContextOptions context = new NativeContextOptions(true,
                skills ? Map.of("review", new NativeContextOptions.SkillPin("1.0.0", pin)) : Map.of(), 32, 16384, 65536, 1024, 32768);
        return new NativeOptions(true, URI.create("http://127.0.0.1:9/v1/chat/completions"), "fixture", "", true,
                Duration.ofSeconds(2), Duration.ofSeconds(20), 8, 24, 1000, 4096,
                1_048_576, 2_097_152, 65_536, 16_384, Duration.ofSeconds(3), Map.of(), contextBytes,
                context, McpOptions.defaults());
    }
    private SessionRequest project() { return new SessionRequest(new Project(UUID.randomUUID(), "M6 fixture", workspace, Instant.now())); }
    private RunRequest request() { return new RunRequest(UUID.randomUUID(), PROMPT); }
    private static NativeModel.ToolCall skill(String id, String name) {
        return new NativeModel.ToolCall(id, "load_skill", JSON.createObjectNode().put("name", name).toString());
    }
    private static NativeModel.ToolCall read(String id) {
        return new NativeModel.ToolCall(id, "read_file", "{\"path\":\"observations.txt\"}");
    }
    private static NativeModel.ToolCall write(String id, String path, String content) {
        return new NativeModel.ToolCall(id, "write_file", JSON.createObjectNode().put("path", path).put("content", content).toString());
    }
    private static NativeModel.Turn turn(String text, NativeModel.ToolCall... calls) {
        return new NativeModel.Turn(text, List.of(calls), new NativeModel.Usage(10, 2, 12));
    }
    private static final class MemoryJournal implements RuntimeJournal {
        RuntimeCheckpoint latest;
        String pending;
        boolean pauseOnSave;
        boolean pauseOnCompaction;
        final Set<String> used = new HashSet<>();
        final List<String> begun = new ArrayList<>();
        @Override public void save(RuntimeCheckpoint checkpoint) {
            assertNull(pending); latest = checkpoint;
            boolean compacted;
            try { compacted = JSON.readTree(checkpoint.content()).path("compactions").asInt() > 0; }
            catch (Exception invalid) { throw new AssertionError(invalid); }
            if (pauseOnSave || pauseOnCompaction && compacted)
                throw new RuntimePauseException("Synthetic pause at a committed boundary");
        }
        @Override public void begin(String id, String kind, String description) {
            assertNull(pending); assertTrue(used.add(id)); pending = id; begun.add(id);
        }
        @Override public void complete(String id, RuntimeCheckpoint checkpoint) {
            assertEquals(id, pending); latest = checkpoint; pending = null;
        }
    }
    private static final class ScriptedModel implements NativeModel {
        final ArrayDeque<Turn> turns;
        final List<List<Message>> requests = new ArrayList<>();
        final List<List<ToolDefinition>> definitions = new ArrayList<>();
        final List<Integer> completionBudgets = new ArrayList<>();
        boolean closed;
        ScriptedModel(Turn... turns) { this.turns = new ArrayDeque<>(List.of(turns)); }
        @Override public Turn stream(List<Message> messages, List<ToolDefinition> tools, int completion,
                                     Consumer<String> output, CancellationToken cancellation) {
            assertFalse(closed); requests.add(messages); definitions.add(tools); completionBudgets.add(completion);
            Turn turn = turns.removeFirst(); output.accept(turn.text()); return turn;
        }
        @Override public void close() { closed = true; }
    }
}
