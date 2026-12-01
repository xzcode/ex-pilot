package io.execvori.runtime.nativeapi;

import io.execvori.domain.Session;
import io.execvori.runtime.spi.AgentRuntime;
import io.execvori.runtime.spi.RuntimeAvailability;
import io.execvori.runtime.spi.RuntimeCapability;
import io.execvori.runtime.spi.RuntimeDescriptor;
import io.execvori.runtime.spi.RuntimeSession;
import io.execvori.runtime.spi.SessionRequest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/** Native tool loop; discovery is local-only and never contacts the configured model destination. */
public final class NativeRuntime implements AgentRuntime {
    public static final String ID = "native-api";
    static final String VERSION = "0.5.0";
    private final NativeOptions options;
    private final Supplier<NativeModel> models;
    private final Set<NativeSession> sessions = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean closed = new AtomicBoolean();

    public NativeRuntime(NativeOptions options) { this(options, () -> new OpenAiChatModel(options)); }

    NativeRuntime(NativeOptions options, Supplier<NativeModel> models) {
        this.options = Objects.requireNonNull(options, "options");
        this.models = Objects.requireNonNull(models, "models");
    }

    @Override public RuntimeDescriptor descriptor() {
        return new RuntimeDescriptor(ID, "Native API (reviewed file and named command tools)", VERSION,
                Set.of(RuntimeCapability.STREAMING_TEXT, RuntimeCapability.CANCELLATION,
                        RuntimeCapability.APPROVALS, RuntimeCapability.TOOL_EVENTS, RuntimeCapability.WORKSPACE_EXECUTION,
                        RuntimeCapability.RESUME));
    }

    @Override public RuntimeAvailability availability() {
        if (!options.enabled()) return status(false, "Native API execution is disabled by the operator.");
        if (closed.get()) return status(false, "Native runtime is closed.");
        // A Unix attribute view alone is insufficient (for example the current macOS JDK
        // does not provide SecureDirectoryStream). Probe capabilities, without reading files
        // or contacting the model, and still verify the actual workspace when it is opened.
        try {
            if (!NativeTools.supportsWorkspace(Path.of("").toAbsolutePath().toRealPath())) {
                return status(false, "The M4 file profile requires POSIX link counts and SecureDirectoryStream; this host/filesystem is unsupported.");
            }
        } catch (IOException unavailable) {
            return status(false, "The M4 POSIX secure-directory file profile could not be verified on this host.");
        }
        if (!options.apiKeyEnvironment().isEmpty()) {
            String key = System.getenv(options.apiKeyEnvironment());
            if (key == null || key.isBlank()) return status(false, "The configured native API key environment variable is not available.");
        }
        return status(true, "Configured destination: " + options.endpoint() + "; model: " + options.model()
                + ". Prompt and selected tool results are sent there. Model access is unverified; named commands run on the host after individual approval.");
    }

    private RuntimeAvailability status(boolean available, String message) {
        return new RuntimeAvailability(ID, available, VERSION, message);
    }

    @Override public RuntimeSession openSession(SessionRequest request) {
        return createSession(request, null);
    }

    @Override public RuntimeSession resumeSession(SessionRequest request, String checkpoint) {
        Objects.requireNonNull(checkpoint, "checkpoint");
        try { return createSession(request, checkpoint); }
        catch (NativeModelException | NativeTools.ToolException invalid) {
            throw new IllegalArgumentException("Native checkpoint is incompatible with the current workspace, profile or remaining budgets");
        }
    }

    private RuntimeSession createSession(SessionRequest request, String checkpoint) {
        Objects.requireNonNull(request, "request");
        RuntimeAvailability readiness = availability();
        if (!readiness.available()) throw new IllegalStateException(readiness.message());
        try {
            Path workspace = request.project().workspace().toRealPath();
            if (workspace.getParent() == null || !Files.isDirectory(workspace)) {
                throw new IllegalArgumentException("Native execution requires an existing non-root workspace");
            }
            NativeTools.assertSupported(workspace);
            String binding = NativeContext.binding(workspace, options);
            if (checkpoint != null) {
                NativeContext restored = NativeContext.restore(checkpoint, binding, options);
                try (NativeTools validation = new NativeTools(workspace, options.commands(), options.commandTimeout(),
                        options.maxFileBytes(), options.maxOutputChars())) {
                    for (NativeModel.Message message : restored.history)
                        for (NativeModel.ToolCall call : message.toolCalls()) validation.validate(call);
                }
            }
            NativeSession session = new NativeSession(this, options, workspace,
                    new Session(UUID.randomUUID(), request.project().id(), ID, Instant.now()), models, binding, checkpoint);
            sessions.add(session);
            if (closed.get()) { session.close(); throw new IllegalStateException("Native runtime is closed"); }
            return session;
        } catch (IOException failure) {
            throw new IllegalArgumentException("Native workspace does not support the required file boundary");
        }
    }

    void forget(NativeSession session) { sessions.remove(session); }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        List<NativeSession> snapshot = List.copyOf(sessions);
        snapshot.forEach(NativeSession::cancel);
        snapshot.forEach(NativeSession::close);
    }
}
