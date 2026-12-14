package io.execvori.runtime.codex;

import io.execvori.domain.Project;
import io.execvori.domain.Session;
import io.execvori.runtime.spi.AgentRuntime;
import io.execvori.runtime.spi.RuntimeAvailability;
import io.execvori.runtime.spi.RuntimeCapability;
import io.execvori.runtime.spi.RuntimeCleanupException;
import io.execvori.runtime.spi.RuntimeDescriptor;
import io.execvori.runtime.spi.RuntimeSession;
import io.execvori.runtime.spi.SessionRequest;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Opt-in local adapter for the Codex app-server v2 protocol. Authentication remains owned by Codex.
 * APPROVALS means one-time, verified in-workspace file changes; command escalation is always denied.
 */
public final class CodexRuntime implements AgentRuntime {
    static final String ID = "codex";
    private static final Pattern VERSION = Pattern.compile("codex-cli ([A-Za-z0-9.+_-]{1,80})");
    private final CodexOptions options;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Set<CodexSession> sessions = ConcurrentHashMap.newKeySet();
    private volatile String version = "unprobed";
    private volatile RuntimeAvailability lastAvailability;
    private volatile long lastProbe;

    public CodexRuntime(CodexOptions options) { this.options = Objects.requireNonNull(options, "options"); }

    @Override
    public RuntimeDescriptor descriptor() {
        return new RuntimeDescriptor(ID, "Codex app-server (scoped file approvals)", "0.3.0",
                Set.of(RuntimeCapability.STREAMING_TEXT, RuntimeCapability.CANCELLATION,
                        RuntimeCapability.APPROVALS, RuntimeCapability.TOOL_EVENTS, RuntimeCapability.WORKSPACE_EXECUTION, RuntimeCapability.IMAGE_INPUT));
    }

    @Override
    public synchronized RuntimeAvailability availability() {
        if (!options.enabled()) return new RuntimeAvailability(ID, false, version, "Codex execution is disabled by the operator.");
        if (closed.get()) return new RuntimeAvailability(ID, false, version, "Codex runtime is closed.");
        if (lastAvailability != null && System.nanoTime() - lastProbe < Duration.ofSeconds(30).toNanos()) return lastAvailability;
        RuntimeAvailability result;
        try {
            Probe versionProbe = probe(command("--version"), null, options.startupTimeout());
            Matcher match = VERSION.matcher(versionProbe.output());
            if (versionProbe.exitCode() != 0 || !match.find()) {
                result = new RuntimeAvailability(ID, false, version, "Local Codex executable/version check failed.");
            } else {
                version = match.group(1);
                Probe login = probe(command("login", "status"), null, options.startupTimeout());
                boolean loggedIn = login.exitCode() == 0 && login.output().toLowerCase(java.util.Locale.ROOT).contains("logged in");
                result = new RuntimeAvailability(ID, loggedIn, version, loggedIn
                        ? "Local version and login checks passed; app-server startup, model access and quota are not verified."
                        : "Codex reports no usable local login; authenticate with the Codex CLI.");
            }
        } catch (IOException | ProtocolException failure) {
            result = new RuntimeAvailability(ID, false, version, "Local Codex preflight failed or timed out.");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            result = new RuntimeAvailability(ID, false, version, "Local Codex preflight was interrupted.");
        }
        lastProbe = System.nanoTime();
        return lastAvailability = result;
    }

    @Override
    public RuntimeSession openSession(SessionRequest request) {
        Objects.requireNonNull(request, "request");
        if (!options.enabled()) throw new IllegalStateException("Codex runtime is disabled");
        if (closed.get()) throw new IllegalStateException("Codex runtime is closed");
        Path workspace = canonicalGitRoot(request.project());
        CodexSession session = new CodexSession(this, options, workspace,
                new Session(UUID.randomUUID(), request.project().id(), ID, Instant.now()));
        sessions.add(session);
        if (closed.get()) {
            session.close();
            throw new IllegalStateException("Codex runtime is closed");
        }
        return session;
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        List<CodexSession> snapshot = List.copyOf(sessions);
        snapshot.forEach(CodexSession::cancel);
        // A slow process must not multiply shutdown time by the configured worker count.
        List<Thread> closers = snapshot.stream().map(session -> Thread.ofVirtual().start(session::close)).toList();
        boolean interrupted = Thread.interrupted();
        long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
        for (Thread closer : closers) {
            while (closer.isAlive() && System.nanoTime() < deadline) {
                try { closer.join(Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()))); }
                catch (InterruptedException ignored) { interrupted = true; }
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    List<String> command(String... suffix) {
        List<String> command = new ArrayList<>();
        command.add(options.executable());
        command.addAll(options.arguments());
        command.addAll(List.of(suffix));
        return command;
    }

    String installedVersion() { return version; }
    void forget(CodexSession session) { sessions.remove(session); }

    private Path canonicalGitRoot(Project project) {
        try {
            Path workspace = project.workspace().toRealPath();
            if (!Files.isDirectory(workspace)) throw new IllegalArgumentException("Codex workspace must be an existing directory");
            Probe git = probe(List.of("git", "-C", workspace.toString(), "rev-parse", "--show-toplevel"),
                    workspace, Duration.ofSeconds(5));
            if (git.exitCode() != 0 || !Path.of(git.output().strip()).toRealPath().equals(workspace)) {
                throw new IllegalArgumentException("Codex workspace must be the existing Git repository root");
            }
            return workspace;
        } catch (IOException | ProtocolException invalid) {
            throw new IllegalArgumentException("Codex workspace must be an accessible Git repository root");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Workspace validation was interrupted");
        }
    }

    // Finder launches can omit Homebrew from PATH, even when the operator explicitly
    // selected its absolute Codex executable. Keep the existing environment and
    // append only that known installation directory. Never add project directories,
    // source shell startup files, or alter auth/managed-policy environment variables.
    static String macCliPath(String executable, String path, String os) {
        if (!os.startsWith("Mac")) return path;
        String directory = switch (executable) {
            case "/opt/homebrew/bin/codex" -> "/opt/homebrew/bin";
            case "/usr/local/bin/codex" -> "/usr/local/bin";
            default -> null;
        };
        if (directory == null) return path;
        String current = path == null || path.isBlank() ? "/usr/bin:/bin:/usr/sbin:/sbin" : path;
        return List.of(current.split(":", -1)).contains(directory) ? current : current + ":" + directory;
    }

    static void prepareCliEnvironment(ProcessBuilder builder) {
        String before = builder.environment().get("PATH");
        String after = macCliPath(builder.command().getFirst(), before, System.getProperty("os.name", ""));
        if (!Objects.equals(before, after) && after != null) builder.environment().put("PATH", after);
    }

    private static Probe probe(List<String> command, Path workspace, Duration timeout) throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        if (workspace == null) prepareCliEnvironment(builder);
        if (workspace != null) {
            builder.directory(workspace.toFile());
            for (String key : List.of("GIT_DIR", "GIT_WORK_TREE", "GIT_COMMON_DIR", "GIT_INDEX_FILE")) builder.environment().remove(key);
            builder.environment().put("GIT_OPTIONAL_LOCKS", "0");
        }
        Process process = builder.start();
        OwnedProcess owned = new OwnedProcess(process);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        AtomicBoolean excessive = new AtomicBoolean();
        Thread reader = Thread.ofVirtual().start(() -> {
            try (var input = process.getInputStream()) {
                byte[] bytes = new byte[1024];
                for (int count; (count = input.read(bytes)) >= 0;) {
                    if (output.size() + count <= 8192) output.write(bytes, 0, count);
                    else excessive.set(true);
                }
            } catch (IOException ignored) { }
        });
        try {
            process.getOutputStream().close();
            if (!owned.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) throw new ProtocolException("Local process check timed out");
            reader.join(1000);
            if (reader.isAlive() || excessive.get()) throw new ProtocolException("Local process check exceeded output bounds");
            return new Probe(process.exitValue(), output.toString(StandardCharsets.UTF_8));
        } finally {
            boolean stopped = owned.stop(Duration.ofSeconds(2));
            reader.interrupt();
            if (!stopped) throw new RuntimeCleanupException("Local process check cleanup could not be confirmed");
        }
    }

    private record Probe(int exitCode, String output) { }
}
