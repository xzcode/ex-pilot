package io.execvori.runtime.external;

import io.execvori.domain.Session;
import io.execvori.runtime.spi.*;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

abstract class ExternalRuntime implements AgentRuntime {
    final ExternalOptions options;
    final String id;
    private final String name;
    private final Set<ExternalSession> sessions = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile RuntimeAvailability lastAvailability;
    private volatile long lastProbe;
    volatile String version = "unprobed";

    ExternalRuntime(String id, String name, ExternalOptions options) {
        this.id = id; this.name = name; this.options = options;
    }
    @Override public RuntimeDescriptor descriptor() {
        var capabilities = java.util.EnumSet.of(RuntimeCapability.STREAMING_TEXT, RuntimeCapability.CANCELLATION,
                RuntimeCapability.APPROVALS, RuntimeCapability.TOOL_EVENTS, RuntimeCapability.WORKSPACE_EXECUTION);
        if (supportsImageInput()) capabilities.add(RuntimeCapability.IMAGE_INPUT);
        return new RuntimeDescriptor(id, name + " (scoped file tools)", "0.3.0", Set.copyOf(capabilities));
    }
    boolean supportsImageInput() { return false; }
    @Override public synchronized RuntimeAvailability availability() {
        if (!options.enabled()) return new RuntimeAvailability(id, false, version, name + " execution is disabled by the operator.");
        if (closed.get()) return new RuntimeAvailability(id, false, version, name + " runtime is closed.");
        if (lastAvailability != null && System.nanoTime() - lastProbe < Duration.ofSeconds(30).toNanos()) return lastAvailability;
        RuntimeAvailability result;
        try {
            Probe probe = probe(command("--version"), null, options.startupTimeout());
            version = parseVersion(probe.output());
            if (probe.exitCode() != 0 || version == null) {
                version = "unsupported";
                result = new RuntimeAvailability(id, false, version, name + " executable or supported protocol version was not found.");
            } else result = authenticateStatus();
        } catch (IOException | RuntimeException failed) {
            result = new RuntimeAvailability(id, false, version, name + " executable check failed or timed out.");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            result = new RuntimeAvailability(id, false, version, "Provider preflight was interrupted.");
        }
        lastProbe = System.nanoTime();
        return lastAvailability = result;
    }

    abstract String parseVersion(String output);
    RuntimeAvailability authenticateStatus() throws IOException, InterruptedException {
        return new RuntimeAvailability(id, true, version, name + " executable is available; authentication, model access and protocol isolation are verified when a run starts.");
    }
    abstract ExternalSession newSession(Path workspace, Session metadata);

    @Override public RuntimeSession openSession(SessionRequest request) {
        if (!options.enabled() || closed.get()) throw new IllegalStateException(name + " runtime is disabled or closed");
        try {
            Path workspace = request.project().workspace().toRealPath();
            if (workspace.getParent() == null || !Files.isDirectory(workspace) || !Files.exists(workspace.resolve(".git")))
                throw new IllegalArgumentException("Provider workspace must be an existing Git repository root");
            Probe git = probe(List.of("git", "--no-optional-locks", "-C", workspace.toString(), "rev-parse", "--show-toplevel"),
                    workspace, Duration.ofSeconds(5));
            if (git.exitCode() != 0 || !Path.of(git.output().strip()).toRealPath().equals(workspace))
                throw new IllegalArgumentException("Provider workspace must be an existing Git repository root");
            ExternalSession session = newSession(workspace, new Session(UUID.randomUUID(), request.project().id(), id, Instant.now()));
            sessions.add(session);
            if (closed.get()) { session.close(); throw new IllegalStateException("Provider runtime is closed"); }
            return session;
        } catch (IOException failure) { throw new IllegalArgumentException("Provider workspace is not an accessible Git root"); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException("Workspace check interrupted"); }
    }
    List<String> command(String... suffix) {
        List<String> command = new ArrayList<>();
        command.add(options.executable()); command.addAll(options.arguments()); command.addAll(List.of(suffix));
        return command;
    }
    void forget(ExternalSession session) { sessions.remove(session); }
    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        List<ExternalSession> snapshot = List.copyOf(sessions);
        snapshot.forEach(ExternalSession::cancel);
        List<Thread> closers = snapshot.stream().map(session -> Thread.ofVirtual().start(session::close)).toList();
        boolean interrupted = Thread.interrupted();
        long deadline = System.nanoTime() + Duration.ofSeconds(4).toNanos();
        for (Thread closer : closers) {
            try { if (closer.isAlive() && System.nanoTime() < deadline) closer.join(Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()))); }
            catch (InterruptedException ignored) { interrupted = true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    static Probe probe(List<String> command, Path cwd, Duration timeout) throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        if (cwd != null) {
            builder.directory(cwd.toFile());
            for (String key : List.of("GIT_DIR", "GIT_WORK_TREE", "GIT_COMMON_DIR", "GIT_INDEX_FILE", "GIT_OBJECT_DIRECTORY", "GIT_ALTERNATE_OBJECT_DIRECTORIES", "GIT_NAMESPACE"))
                builder.environment().remove(key);
            builder.environment().put("GIT_OPTIONAL_LOCKS", "0");
        }
        OwnedProcess owned = new OwnedProcess(builder.start());
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        AtomicBoolean excessive = new AtomicBoolean();
        Thread reader = Thread.ofVirtual().start(() -> {
            try (var input = owned.process().getInputStream()) {
                byte[] buffer = new byte[2048];
                for (int count; (count = input.read(buffer)) != -1;) {
                    if (bytes.size() + count <= 8192) bytes.write(buffer, 0, count); else excessive.set(true);
                }
            } catch (IOException ignored) { }
        });
        try {
            owned.process().getOutputStream().close();
            if (!owned.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) throw new ProviderException("Provider preflight timed out");
            reader.join(1000);
            if (reader.isAlive() || excessive.get()) throw new ProviderException("Provider preflight exceeded its output bound");
            return new Probe(owned.process().exitValue(), bytes.toString(StandardCharsets.UTF_8));
        } finally {
            boolean stopped = owned.stop(Duration.ofSeconds(2));
            reader.interrupt();
            if (!stopped) throw new RuntimeCleanupException("Provider preflight cleanup could not be confirmed");
        }
    }
    record Probe(int exitCode, String output) { }
}
