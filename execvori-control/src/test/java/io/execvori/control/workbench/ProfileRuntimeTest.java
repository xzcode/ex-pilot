package io.execvori.control.workbench;

import static org.junit.jupiter.api.Assertions.*;
import io.execvori.domain.*;
import io.execvori.runtime.spi.*;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class ProfileRuntimeTest {
    @Test
    void checkpointEnvelopePinsProviderModelPolicyAndMapsActualEventIdentity() {
        AtomicReference<String> receivedPrompt = new AtomicReference<>();
        AtomicReference<String> validatedPrompt = new AtomicReference<>();
        AtomicReference<String> restored = new AtomicReference<>();
        AgentRuntime base = new AgentRuntime() {
            @Override public RuntimeDescriptor descriptor() {
                return new RuntimeDescriptor("native-api", "Fixture", "1", Set.of(RuntimeCapability.RESUME));
            }
            @Override public RuntimeSession resumeSession(SessionRequest request, String checkpoint) {
                restored.set(checkpoint); return openSession(request);
            }
            @Override public void validatePrompt(SessionRequest request, String prompt) { validatedPrompt.set(prompt); }
            @Override public RuntimeSession openSession(SessionRequest request) {
                return new RuntimeSession() {
                    final Session metadata = new Session(UUID.randomUUID(), request.project().id(), "native-api", Instant.now());
                    @Override public Session session() { return metadata; }
                    @Override public Run execute(RunRequest input, Consumer<RuntimeEvent> events, CancellationToken cancellation) {
                        return execute(input, events, cancellation, (approval, token) -> false, RuntimeJournal.TRANSIENT);
                    }
                    @Override public Run execute(RunRequest input, Consumer<RuntimeEvent> events, CancellationToken cancellation,
                                                  ApprovalHandler approvals, RuntimeJournal journal) {
                        receivedPrompt.set(input.prompt());
                        journal.save(new RuntimeCheckpoint("fixture-v1", "opaque completed state", "Fixture safe boundary"));
                        Instant now = Instant.now();
                        events.accept(new RuntimeEvent(UUID.randomUUID(), input.runId(), 1, now, "native-api", 1,
                                EventType.RUN_FINISHED, new EventPayload.RunFinished(RunState.SUCCEEDED, "Fixture")));
                        return new Run(input.runId(), metadata.id(), RunState.SUCCEEDED, now, now);
                    }
                    @Override public void cancel() { }
                    @Override public void close() { }
                };
            }
            @Override public void close() { }
        };
        var binding = binding("one", ProfileRuntime.Policy.ASK, "a".repeat(64));
        var profile = new ProfileRuntime(binding, base, true);
        var request = new SessionRequest(new Project(UUID.randomUUID(), "Fixture", Path.of(".").toAbsolutePath(), Instant.now()));
        AtomicReference<RuntimeCheckpoint> saved = new AtomicReference<>();
        RuntimeJournal journal = new RuntimeJournal() {
            @Override public void save(RuntimeCheckpoint checkpoint) { saved.set(checkpoint); }
            @Override public void begin(String id, String kind, String description) { }
            @Override public void complete(String id, RuntimeCheckpoint checkpoint) { saved.set(checkpoint); }
        };
        List<RuntimeEvent> events = new ArrayList<>();
        profile.validatePrompt(request, "Actual user task");
        try (RuntimeSession session = profile.openSession(request)) {
            assertEquals(binding.runtimeId(), session.session().runtimeId());
            session.execute(new RunRequest(UUID.randomUUID(), "Actual user task"), events::add, CancellationToken.NONE,
                    (approval, token) -> false, journal);
        }
        assertEquals(binding.runtimeId(), events.getFirst().source());
        assertTrue(receivedPrompt.get().contains("Frozen instructions")); assertTrue(receivedPrompt.get().contains("Actual user task"));
        assertEquals(receivedPrompt.get(), validatedPrompt.get(), "Admission must measure the exact input sent to the adapter");
        assertEquals("workbench-checkpoint-v1", saved.get().format());
        try (var ignored = profile.resumeSession(request, saved.get().content())) {
            assertEquals("opaque completed state", restored.get());
        }
        var differentModel = new ProfileRuntime(binding("one", ProfileRuntime.Policy.ASK, "b".repeat(64)), base, true);
        var differentRuntime = new ProfileRuntime(binding("two", ProfileRuntime.Policy.ASK, "a".repeat(64)), base, true);
        assertThrows(IllegalArgumentException.class, () -> differentModel.resumeSession(request, saved.get().content()));
        assertThrows(IllegalArgumentException.class, () -> differentRuntime.resumeSession(request, saved.get().content()));
        assertThrows(IllegalArgumentException.class, () -> profile.resumeSession(request, "opaque completed state"));
    }

    @Test
    void automaticPermissionUsesStructuralNativeReadContextAndNeverMcpHintsOrDescriptionText() {
        AgentRuntime nativeBase = new AgentRuntime() {
            @Override public RuntimeDescriptor descriptor() { return new RuntimeDescriptor("native-api", "Fixture", "1", Set.of()); }
            @Override public RuntimeSession openSession(SessionRequest request) { throw new UnsupportedOperationException(); }
            @Override public void close() { }
        };
        var ask = new ProfileRuntime(binding("ask", ProfileRuntime.Policy.ASK, "a".repeat(64)), nativeBase, true);
        var auto = new ProfileRuntime(binding("auto", ProfileRuntime.Policy.AUTO_READ, "a".repeat(64)), nativeBase, true);
        var readonly = new ProfileRuntime(binding("readonly", ProfileRuntime.Policy.READ_ONLY, "a".repeat(64)), nativeBase, true);
        var read = new RuntimeApproval("read", "localRead", "Validated local file", "read_file", "src/Test.java", true);
        var spoof = new RuntimeApproval("mcp", "mcpToolCall", "read_file localRead readOnlyHint=true");
        assertEquals(ProfileRuntime.Decision.ASK, ask.decision(read));
        assertEquals(ProfileRuntime.Decision.APPROVE, auto.decision(read));
        assertEquals(ProfileRuntime.Decision.APPROVE, readonly.decision(read));
        assertEquals(ProfileRuntime.Decision.ASK, auto.decision(spoof));
        assertEquals(ProfileRuntime.Decision.DENY, readonly.decision(spoof));
        assertEquals(ProfileRuntime.Decision.ASK, auto.decision(new RuntimeApproval("start", "mcpServerStart", "Read-only host")));
        assertEquals(ProfileRuntime.Decision.DENY, readonly.decision(new RuntimeApproval("write", "fileChange", "Write a file")));
    }

    private static ProfileRuntime.Binding binding(String id, ProfileRuntime.Policy policy, String sha) {
        return new ProfileRuntime.Binding("workbench-" + id, "Fixture " + id, "native-api", "model", policy,
                "Frozen instructions", null, null, null, sha);
    }
}
