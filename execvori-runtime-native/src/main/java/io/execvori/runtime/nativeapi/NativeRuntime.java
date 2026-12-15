package io.execvori.runtime.nativeapi;

import io.execvori.domain.Session;
import io.execvori.runtime.spi.AgentRuntime;
import io.execvori.runtime.spi.RuntimeAvailability;
import io.execvori.runtime.spi.RuntimeCapability;
import io.execvori.runtime.spi.RuntimeDescriptor;
import io.execvori.runtime.spi.RuntimeContextView;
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
    static final String VERSION = "0.7.0";
    private final NativeOptions options;
    private final Supplier<NativeModel> models;
    private final Supplier<String> apiKeys;
    private final Set<NativeSession> sessions = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean closed = new AtomicBoolean();

    public NativeRuntime(NativeOptions options) { this(options, () -> new OpenAiChatModel(options)); }

    /** Credentials stay in the local operator's resolver, outside task payloads and option records. */
    public static NativeRuntime withApiKey(NativeOptions options, Supplier<String> apiKeys) {
        Objects.requireNonNull(apiKeys, "apiKeys");
        return new NativeRuntime(options, () -> new OpenAiChatModel(options, apiKeys), apiKeys);
    }

    NativeRuntime(NativeOptions options, Supplier<NativeModel> models) {
        this(options, models, () -> options.apiKeyEnvironment().isEmpty() ? null : System.getenv(options.apiKeyEnvironment()));
    }

    private NativeRuntime(NativeOptions options, Supplier<NativeModel> models, Supplier<String> apiKeys) {
        this.options = Objects.requireNonNull(options, "options");
        this.models = Objects.requireNonNull(models, "models");
        this.apiKeys = Objects.requireNonNull(apiKeys, "apiKeys");
    }

    @Override public RuntimeDescriptor descriptor() {
        return new RuntimeDescriptor(ID, "Native API (reviewed files, commands and optional local extensions)", VERSION,
                Set.of(RuntimeCapability.STREAMING_TEXT, RuntimeCapability.CANCELLATION,
                        RuntimeCapability.APPROVALS, RuntimeCapability.TOOL_EVENTS, RuntimeCapability.WORKSPACE_EXECUTION,
                        RuntimeCapability.RESUME, RuntimeCapability.MCP_TOOLS,
                        RuntimeCapability.SKILLS, RuntimeCapability.REPOSITORY_INSTRUCTIONS, RuntimeCapability.IMAGE_INPUT));
    }

    /** This preview neither checks provider credentials nor starts configured MCP programs. */
    @Override public RuntimeContextView context(SessionRequest request) {
        Objects.requireNonNull(request, "request");
        Path workspace;
        try { workspace = request.project().workspace().toRealPath(); }
        catch (IOException missing) { throw new IllegalArgumentException("The context workspace is unavailable"); }
        if (workspace.getParent() == null || !NativeTools.supportsWorkspace(workspace))
            return RuntimeContextView.unsupported(ID, workspace.toString(),
                    "Local source inspection requires the supported POSIX secure-directory file profile.");
        RepositoryContext repository = RepositoryContext.load(workspace, options.context());
        return new RuntimeContextView(ID, true, workspace.toString(), bindingFor(workspace, repository),
                repository.instructions().stream().map(source -> new RuntimeContextView.InstructionSource(
                        source.path(), source.scope(), source.sha256())).toList(),
                repository.skills().stream().map(source -> new RuntimeContextView.SkillSource(
                        source.name(), source.version(), source.description(), source.path(), source.sha256())).toList(),
                new java.util.TreeMap<>(options.mcp().servers()).entrySet().stream().map(entry ->
                        new RuntimeContextView.McpServer(entry.getKey(), entry.getValue().allowedTools().stream().sorted().toList(),
                                entry.getValue().environment().stream().sorted().toList(), "stdio / MCP 2025-11-25")).toList(),
                List.of("runtime-policy", "user-task", "repository-nearest-scope", "selected-skills", "tool-results"),
                "Local metadata only. MCP discovery requires approval to start a trusted host program, then approval for each tool call. "
                        + "Repository and skill sources cannot grant tools or permissions. Source changes invalidate continuation; "
                        + "live MCP catalog compatibility is checked after approved startup, before any model request or tool call.");
    }

    private String bindingFor(Path workspace, RepositoryContext repository) {
        return NativeContext.binding(workspace, options, repository);
    }

    @Override public void validatePrompt(SessionRequest request, String prompt) {
        validateImages(request, prompt, List.of());
    }

    @Override public void validateImages(SessionRequest request, String prompt, List<io.execvori.runtime.spi.RunImage> images) {
        Objects.requireNonNull(request, "request");
        try {
            Path workspace = request.project().workspace().toRealPath();
            RepositoryContext repository = RepositoryContext.load(workspace, options.context());
            String base = bindingFor(workspace, repository);
            NativeContext context = NativeContext.fresh(prompt, NativeContext.imageBinding(base, images), options);
            context.attachImages(base, images);
            context.attachRepository(repository);
            // Construction and local definitions are passive. MCP discovery still needs its own
            // approved startup; its later catalog is checked again before any model request.
            try (NativeToolset tools = new NativeToolset(workspace, options, repository)) {
                int completion = (int) Math.min(options.maxCompletionTokens(), options.maxReportedTokens());
                int bytes = context.requestBytes(options, tools.definitions(), completion);
                if (bytes > options.maxContextBytes() || bytes > options.maxRequestBytes())
                    throw new IllegalArgumentException("The complete native input requires " + bytes
                            + " JSON bytes, exceeding the configured context/request budget of "
                            + Math.min(options.maxContextBytes(), options.maxRequestBytes())
                            + " bytes. Shorten the reviewed context or select a configuration with a larger budget.");
            }
        } catch (IOException unavailable) {
            throw new IllegalArgumentException("The native input workspace is unavailable");
        } catch (NativeModelException | NativeTools.ToolException | RepositoryContext.ContextException invalid) {
            throw new IllegalArgumentException("Native input cannot be admitted: " + invalid.getMessage());
        }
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
            String key = apiKeys.get();
            if (key == null || key.isBlank()) return status(false, "The configured native API credential is not available.");
        }
        return status(true, "Configured destination: " + options.endpoint() + "; model: " + options.model()
                + ". Prompt and selected tool results are sent there. Model access is unverified; named commands run on the host after individual approval.");
    }

    private RuntimeAvailability status(boolean available, String message) {
        return new RuntimeAvailability(ID, available, VERSION, message);
    }

    @Override public RuntimeSession openSession(SessionRequest request) {
        return createSession(request, null, List.of());
    }

    @Override public RuntimeSession resumeSession(SessionRequest request, String checkpoint) {
        return resumeSessionWithImages(request, checkpoint, List.of());
    }

    @Override public RuntimeSession resumeSessionWithImages(SessionRequest request, String checkpoint,
                                                            List<io.execvori.runtime.spi.RunImage> images) {
        Objects.requireNonNull(checkpoint, "checkpoint");
        try { return createSession(request, checkpoint, images); }
        catch (NativeModelException | NativeTools.ToolException | RepositoryContext.ContextException invalid) {
            throw new IllegalArgumentException("Native checkpoint is incompatible with the current workspace, profile or remaining budgets");
        }
    }

    private RuntimeSession createSession(SessionRequest request, String checkpoint, List<io.execvori.runtime.spi.RunImage> images) {
        Objects.requireNonNull(request, "request");
        RuntimeAvailability readiness = availability();
        if (!readiness.available()) throw new IllegalStateException(readiness.message());
        try {
            Path workspace = request.project().workspace().toRealPath();
            if (workspace.getParent() == null || !Files.isDirectory(workspace)) {
                throw new IllegalArgumentException("Native execution requires an existing non-root workspace");
            }
            NativeTools.assertSupported(workspace);
            RepositoryContext repository = RepositoryContext.load(workspace, options.context());
            String binding = bindingFor(workspace, repository);
            if (checkpoint != null) {
                NativeContext restored = NativeContext.restore(checkpoint, NativeContext.imageBinding(binding, images), options);
                restored.attachImages(binding, images);
                restored.attachRepository(repository);
                try (NativeToolset validation = new NativeToolset(workspace, options, repository)) {
                    for (NativeModel.Message message : restored.history)
                        for (NativeModel.ToolCall call : message.toolCalls())
                            if (!restored.harness.isRejected(call)) validation.validateSeed(call);
                }
            }
            NativeSession session = new NativeSession(this, options, workspace,
                    new Session(UUID.randomUUID(), request.project().id(), ID, Instant.now()), models, binding, checkpoint, repository);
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
