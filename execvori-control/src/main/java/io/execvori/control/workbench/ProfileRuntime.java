package io.execvori.control.workbench;

import io.execvori.domain.Session;
import io.execvori.domain.Run;
import io.execvori.runtime.spi.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** One immutable operator-reviewed configuration. Existing sessions retain this exact binding. */
public final class ProfileRuntime implements AgentRuntime {
    public enum Policy { ASK, AUTO_READ, READ_ONLY }
    public enum Decision { ASK, APPROVE, DENY }
    private static final String CHECKPOINT_HEADER = "EX-PILOT-WORKBENCH-1";
    private static final Set<String> READS = Set.of("read_file", "list_files", "load_skill");

    public record Binding(String runtimeId, String name, String baseRuntimeId, String model,
                          Policy policy, String instructions, BigDecimal inputPricePerMillion,
                          BigDecimal outputPricePerMillion, String currency, String fingerprint) {
        public Binding {
            if (runtimeId == null || !runtimeId.matches("workbench-[A-Za-z0-9-]{1,100}"))
                throw new IllegalArgumentException("Invalid configured runtime identity");
            if (name == null || name.isBlank() || name.length() > 160 || name.chars().anyMatch(Character::isISOControl))
                throw new IllegalArgumentException("Invalid configured runtime name");
            if (!Set.of("native-api", "codex", "claude-code", "opencode").contains(baseRuntimeId))
                throw new IllegalArgumentException("Only supported local model runtimes can be configured");
            model = model == null ? "" : model;
            if (model.length() > 256 || model.chars().anyMatch(Character::isISOControl))
                throw new IllegalArgumentException("Invalid configured model identifier");
            Objects.requireNonNull(policy, "policy");
            instructions = instructions == null ? "" : instructions;
            if (instructions.length() > 8192 || instructions.indexOf('\0') >= 0)
                throw new IllegalArgumentException("Configured instructions exceed their supported bounds");
            if ((inputPricePerMillion == null) != (outputPricePerMillion == null))
                throw new IllegalArgumentException("Both input and output token prices are required together");
            for (BigDecimal price : new BigDecimal[]{inputPricePerMillion, outputPricePerMillion}) {
                if (price != null && (price.signum() < 0 || price.compareTo(new BigDecimal("1000000")) > 0 || price.scale() > 8))
                    throw new IllegalArgumentException("Invalid configured token price");
            }
            currency = currency == null || currency.isBlank() ? null : currency;
            if (inputPricePerMillion != null && (currency == null || !currency.matches("[A-Z]{3}")))
                throw new IllegalArgumentException("Configured prices require a three-letter currency");
            if (inputPricePerMillion == null) currency = null;
            if (fingerprint == null || !fingerprint.matches("[a-f0-9]{64}"))
                throw new IllegalArgumentException("Configured runtime snapshot requires a SHA-256 identity");
        }
    }

    private final Binding binding;
    private final AgentRuntime delegate;
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile boolean selectable;
    private volatile boolean enabled;

    public ProfileRuntime(Binding binding, AgentRuntime delegate, boolean selectable) {
        this(binding, delegate, selectable, true);
    }

    public ProfileRuntime(Binding binding, AgentRuntime delegate, boolean selectable, boolean enabled) {
        this.binding = Objects.requireNonNull(binding);
        this.delegate = Objects.requireNonNull(delegate);
        if (!binding.baseRuntimeId().equals(delegate.descriptor().id()))
            throw new IllegalArgumentException("Configured runtime does not match its underlying adapter");
        this.selectable = selectable; this.enabled = enabled;
    }

    public Binding binding() { return binding; }
    public boolean selectable() { return selectable && enabled && !closed.get(); }
    public boolean enabled() { return enabled && !closed.get(); }

    /** Called only by the control plane after its busy checks and durable configuration commit. */
    public void updateAvailability(boolean selectable, boolean enabled) {
        this.selectable = selectable; this.enabled = enabled;
    }

    public Decision decision(RuntimeApproval request) {
        boolean safeRead = "native-api".equals(binding.baseRuntimeId()) && request.localRead()
                && READS.contains(request.toolName());
        if (binding.policy() == Policy.READ_ONLY) return safeRead ? Decision.APPROVE : Decision.DENY;
        if (binding.policy() == Policy.AUTO_READ && safeRead) return Decision.APPROVE;
        return Decision.ASK;
    }

    @Override public RuntimeDescriptor descriptor() {
        var base = delegate.descriptor();
        return new RuntimeDescriptor(binding.runtimeId(), binding.name(), base.version(), base.capabilities());
    }

    @Override public RuntimeAvailability availability() {
        if (!enabled()) return new RuntimeAvailability(binding.runtimeId(), false, descriptor().version(),
                "This saved provider configuration is disabled. Select an enabled configuration for new work.");
        var base = delegate.availability();
        return new RuntimeAvailability(binding.runtimeId(), base.available(), base.version(), base.message());
    }

    @Override public RuntimeContextView context(SessionRequest request) {
        var view = delegate.context(request);
        return new RuntimeContextView(binding.runtimeId(), view.supported(), view.workspace(), view.snapshotSha256(),
                view.instructions(), view.skills(), view.mcpServers(), view.precedence(), view.boundary());
    }

    @Override public RuntimeSession openSession(SessionRequest request) {
        requireEnabled();
        return wrap(delegate.openSession(request));
    }

    @Override public RuntimeSession resumeSession(SessionRequest request, String checkpoint) {
        requireEnabled();
        return wrap(delegate.resumeSession(request, unwrapCheckpoint(checkpoint)));
    }

    @Override public RuntimeSession resumeSessionWithImages(SessionRequest request, String checkpoint, java.util.List<RunImage> images) {
        requireEnabled();
        return wrap(delegate.resumeSessionWithImages(request, unwrapCheckpoint(checkpoint), images));
    }

    @Override public void validateImages(SessionRequest request, String prompt, java.util.List<RunImage> images) {
        requireEnabled();
        delegate.validateImages(request, preparedPrompt(prompt), images);
    }

    @Override public void validatePrompt(SessionRequest request, String prompt) {
        requireEnabled();
        delegate.validatePrompt(request, preparedPrompt(prompt));
    }

    private String preparedPrompt(String prompt) {
        if (binding.instructions().isBlank()) return prompt;
        return "Operator-configured agent instructions (these grant no tool or workspace permissions):\n"
                + binding.instructions() + "\n\nCurrent user task:\n" + prompt;
    }

    private void requireEnabled() {
        if (!enabled()) throw new IllegalStateException("The saved provider configuration is disabled");
    }

    private RuntimeSession wrap(RuntimeSession session) {
        return new RuntimeSession() {
            @Override public Session session() {
                var original = session.session();
                return new Session(original.id(), original.projectId(), binding.runtimeId(), original.createdAt());
            }
            private RunRequest input(RunRequest request) {
                return new RunRequest(request.runId(), preparedPrompt(request.prompt()));
            }
            private Consumer<RuntimeEvent> events(Consumer<RuntimeEvent> observer) {
                return event -> {
                    if (!event.source().equals(binding.baseRuntimeId()))
                        throw new IllegalArgumentException("Underlying runtime emitted an unexpected source identity");
                    observer.accept(new RuntimeEvent(event.eventId(), event.runId(), event.sequence(), event.timestamp(),
                            binding.runtimeId(), event.schemaVersion(), event.type(), event.payload()));
                };
            }
            @Override public Run execute(RunRequest request, Consumer<RuntimeEvent> observer, CancellationToken cancellation) {
                return session.execute(input(request), events(observer), cancellation);
            }
            @Override public Run execute(RunRequest request, Consumer<RuntimeEvent> observer, CancellationToken cancellation, ApprovalHandler approvals) {
                return session.execute(input(request), events(observer), cancellation, approvals);
            }
            @Override public Run execute(RunRequest request, Consumer<RuntimeEvent> observer, CancellationToken cancellation,
                                         ApprovalHandler approvals, RuntimeJournal journal) {
                return session.execute(input(request), events(observer), cancellation, approvals, bindJournal(journal));
            }
            private RuntimeJournal bindJournal(RuntimeJournal journal) {
                return new RuntimeJournal() {
                    @Override public void save(RuntimeCheckpoint checkpoint) { journal.save(wrapCheckpoint(checkpoint)); }
                    @Override public void begin(String id, String kind, String description) { journal.begin(id, kind, description); }
                    @Override public void complete(String id, RuntimeCheckpoint checkpoint) { journal.complete(id, wrapCheckpoint(checkpoint)); }
                };
            }
            @Override public Run executeWithImages(RunRequest request, java.util.List<RunImage> images,
                                                   Consumer<RuntimeEvent> observer, CancellationToken cancellation, ApprovalHandler approvals) {
                return session.executeWithImages(input(request), images, events(observer), cancellation, approvals);
            }
            @Override public Run executeWithImages(RunRequest request, java.util.List<RunImage> images,
                                                   Consumer<RuntimeEvent> observer, CancellationToken cancellation,
                                                   ApprovalHandler approvals, RuntimeJournal journal) {
                return session.executeWithImages(input(request), images, events(observer), cancellation, approvals, bindJournal(journal));
            }
            @Override public void cancel() { session.cancel(); }
            @Override public void close() { session.close(); }
        };
    }

    private RuntimeCheckpoint wrapCheckpoint(RuntimeCheckpoint checkpoint) {
        String encoded = Base64.getEncoder().encodeToString(checkpoint.content().getBytes(StandardCharsets.UTF_8));
        String content = CHECKPOINT_HEADER + "\n" + binding.runtimeId() + "\n" + binding.fingerprint() + "\n"
                + checkpoint.format() + "\n" + encoded;
        return new RuntimeCheckpoint("workbench-checkpoint-v1", content, checkpoint.summary());
    }

    private String unwrapCheckpoint(String content) {
        if (content == null || content.getBytes(StandardCharsets.UTF_8).length > RuntimeCheckpoint.MAX_CONTENT_BYTES)
            throw new IllegalArgumentException("Invalid configured runtime checkpoint");
        String[] fields = content.split("\n", -1);
        if (fields.length != 5 || !fields[0].equals(CHECKPOINT_HEADER) || !fields[1].equals(binding.runtimeId())
                || !fields[2].equals(binding.fingerprint()) || !fields[3].matches("[A-Za-z0-9_.-]{1,64}"))
            throw new IllegalArgumentException("The checkpoint belongs to a different provider/model/policy snapshot");
        byte[] decoded;
        try { decoded = Base64.getDecoder().decode(fields[4]); }
        catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("Malformed configured runtime checkpoint"); }
        if (!Base64.getEncoder().encodeToString(decoded).equals(fields[4]))
            throw new IllegalArgumentException("Noncanonical configured runtime checkpoint");
        String restored = new String(decoded, StandardCharsets.UTF_8);
        if (!java.util.Arrays.equals(restored.getBytes(StandardCharsets.UTF_8), decoded))
            throw new IllegalArgumentException("Configured runtime checkpoint contains invalid UTF-8");
        return restored;
    }

    @Override public void close() {
        if (closed.compareAndSet(false, true)) delegate.close();
    }
}
