package io.execvori.runtime.nativeapi;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.execvori.runtime.spi.ApprovalHandler;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.RuntimeApproval;
import io.execvori.runtime.spi.RuntimeCleanupException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** A bounded file profile and explicitly approved, operator-configured direct command invocations. */
public final class NativeTools implements AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Duration CLEANUP_TIMEOUT = Duration.ofSeconds(3);
    private final NativeWorkspace workspace;
    private final Map<String, List<String>> commands;
    private final Duration commandTimeout;
    private final int maxFileBytes;
    private final int maxOutputChars;
    private final Object processGate = new Object();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean executing = new AtomicBoolean();
    private NativeOwnedProcess active;

    public NativeTools(Path workspace, Map<String, List<String>> commands, Duration commandTimeout,
                       int maxFileBytes, int maxOutputChars) {
        if (maxFileBytes < 1 || maxFileBytes > 16384 || maxOutputChars < 256 || maxOutputChars > 1048576
                || commandTimeout == null || commandTimeout.isNegative() || commandTimeout.isZero()
                || commandTimeout.compareTo(Duration.ofHours(1)) > 0)
            throw new IllegalArgumentException("Invalid native tool limits");
        try { this.workspace = new NativeWorkspace(workspace, maxFileBytes); }
        catch (IOException unsupported) { throw new ToolException("Native workspace file isolation is unavailable"); }
        this.commands = validateCommands(commands);
        this.commandTimeout = commandTimeout;
        this.maxFileBytes = maxFileBytes;
        this.maxOutputChars = maxOutputChars;
    }

    public static void assertSupported(Path workspace) throws IOException { NativeWorkspace.assertSupported(workspace); }
    public static boolean supportsWorkspace(Path workspace) {
        try { assertSupported(workspace); return true; }
        catch (IOException | RuntimeException unsupported) { return false; }
    }

    public List<NativeModel.ToolDefinition> definitions() {
        List<NativeModel.ToolDefinition> definitions = new ArrayList<>();
        definitions.add(definition("list_files", "List one existing workspace directory, without recursion. Use '.' for the root. Protected metadata and links are omitted.", schema("path")));
        definitions.add(definition("read_file", "Read one bounded UTF-8 regular file by workspace-relative path. Protected metadata and links are refused.", schema("path")));
        definitions.add(definition("write_file", "Create or replace a bounded UTF-8 file in an existing directory after one-time review of the complete before/after content.", schema("path", "content")));
        if (!commands.isEmpty()) {
            ObjectNode parameters = schema("name");
            var names = ((ObjectNode) parameters.path("properties").path("name")).putArray("enum");
            commands.keySet().forEach(names::add);
            definitions.add(definition("run_command", "Request one configured command by name. Its fixed argv runs directly on the host in the workspace after explicit approval; it is not an OS sandbox.", parameters));
        }
        return List.copyOf(definitions);
    }

    public ToolResult execute(NativeModel.ToolCall call, ApprovalHandler approvals, CancellationToken cancellation,
                              Consumer<EventPayload> observer) {
        Objects.requireNonNull(call); Objects.requireNonNull(approvals); Objects.requireNonNull(cancellation); Objects.requireNonNull(observer);
        check(cancellation);
        if (!executing.compareAndSet(false, true)) throw new IllegalStateException("Native tools execute sequentially");
        try {
            JsonNode arguments = validatedArguments(call);
            if (Set.of("list_files", "read_file").contains(call.name())) {
                String path = string(arguments, "path");
                if (!approvals.authorizeRead(new RuntimeApproval(call.id(), "localRead",
                        "Read local workspace resource: " + path + "\nTool: " + call.name() + "\nWorkspace: " + workspace.root(),
                        call.name(), path, true), cancellation)) return error("The local read was denied by the configured permission policy");
                check(cancellation);
            }
            return switch (call.name()) {
                case "list_files" -> list(arguments, cancellation);
                case "read_file" -> read(arguments, cancellation);
                case "write_file" -> write(call, arguments, approvals, cancellation, observer);
                case "run_command" -> command(call, arguments, approvals, cancellation, observer);
                default -> throw new ToolException("The model requested an unsupported native tool");
            };
        } catch (IOException failure) {
            throw new ToolException("Native tool refused an unsafe, changed, unsupported or inaccessible resource");
        } finally { executing.set(false); }
    }

    /** Validates a complete proposed batch before its first tool is allowed to mutate anything. */
    public void validate(NativeModel.ToolCall call) {
        try { validatedArguments(Objects.requireNonNull(call)); }
        catch (IOException invalid) { throw new ToolException("Native tool arguments violate the supported schema or path boundary"); }
    }

    private JsonNode validatedArguments(NativeModel.ToolCall call) throws IOException {
        JsonNode arguments = arguments(call);
        if (call.name() == null) throw new ToolException("Native tool name is required");
        switch (call.name()) {
            case "list_files" -> {
                validatePathIfText(arguments, false, true); fields(arguments, "path");
            }
            case "read_file" -> {
                validatePathIfText(arguments, false, false); fields(arguments, "path");
            }
            case "write_file" -> {
                validatePathIfText(arguments, true, false);
                if (arguments.path("content").isTextual() && NativeWorkspace.utf8(string(arguments, "content")).length > maxFileBytes)
                    throw new ToolException("Proposed file content exceeds the configured byte limit");
                fields(arguments, "path", "content");
            }
            case "run_command" -> {
                if (arguments.path("name").isTextual() && !commands.containsKey(string(arguments, "name")))
                    throw new ToolException("The requested command name is not configured by the operator");
                fields(arguments, "name");
            }
            default -> throw new ToolException("The model requested an unsupported native tool");
        }
        return arguments;
    }

    /** A malformed field cannot turn an already identified path-boundary violation into repairable feedback. */
    private static void validatePathIfText(JsonNode arguments, boolean write, boolean rootAllowed) throws IOException {
        if (arguments.path("path").isTextual()) NativeWorkspace.validatePath(string(arguments, "path"), write, rootAllowed);
    }

    private ToolResult list(JsonNode arguments, CancellationToken token) throws IOException {
        fields(arguments, "path");
        List<NativeWorkspace.Entry> entries = workspace.list(string(arguments, "path"), 256);
        var result = JSON.createObjectNode(); var array = result.putArray("entries");
        boolean truncated = false;
        for (NativeWorkspace.Entry entry : entries) {
            if (entry.type().equals("truncated")) { truncated = true; continue; }
            ObjectNode item = JSON.createObjectNode().put("name", entry.name()).put("type", entry.type());
            if (result.toString().length() + item.toString().length() + 64 > maxOutputChars) { truncated = true; break; }
            array.add(item);
        }
        result.put("truncated", truncated); check(token);
        return new ToolResult(result.toString(), false, null, truncated);
    }

    private ToolResult read(JsonNode arguments, CancellationToken token) throws IOException {
        fields(arguments, "path");
        NativeWorkspace.Snapshot file = workspace.snapshot(string(arguments, "path"), false);
        check(token);
        if (file.content().length() > maxOutputChars) throw new ToolException("File content exceeds the available tool output limit");
        return new ToolResult(file.content(), false, null, false);
    }

    private ToolResult write(NativeModel.ToolCall call, JsonNode arguments, ApprovalHandler approvals,
                             CancellationToken token, Consumer<EventPayload> observer) throws IOException {
        fields(arguments, "path", "content");
        String content = string(arguments, "content");
        byte[] bytes = NativeWorkspace.utf8(content);
        if (bytes.length > maxFileBytes) throw new ToolException("Proposed file content exceeds the configured byte limit");
        NativeWorkspace.Snapshot before = workspace.snapshot(string(arguments, "path"), true);
        String description = "Write file: " + before.relative() + "\nWorkspace: " + workspace.root()
                + "\n\nBefore [" + (before.exists() ? "existing" : "absent") + "]:\n" + before.content()
                + "\n\nAfter:\n" + content;
        if (description.length() > 65536) throw new ToolException("The complete change cannot fit in an approval");
        check(token);
        boolean allowed = approvals.approve(new RuntimeApproval(call.id(), "fileChange", description), token);
        check(token);
        if (!allowed) return error("The file change was denied");
        if (!workspace.write(before, content)) return error("The reviewed file snapshot changed; no write was performed");
        ObjectNode artifact = JSON.createObjectNode().put("path", before.relative()).put("existed", before.exists())
                .put("before", before.content()).put("after", content).put("beforeSha256", sha256(NativeWorkspace.utf8(before.content())))
                .put("afterSha256", sha256(bytes));
        observer.accept(new EventPayload.Artifact("native-file-change-" + call.id() + ".json", "application/json",
                artifact.toString(), false, "Approved native write; complete reviewed before/after snapshots and SHA-256"));
        return new ToolResult(JSON.createObjectNode().put("path", before.relative()).put("sha256", sha256(bytes))
                .put("bytes", bytes.length).toString(), false, null, false);
    }

    private ToolResult command(NativeModel.ToolCall call, JsonNode arguments, ApprovalHandler approvals,
                               CancellationToken token, Consumer<EventPayload> observer) throws IOException {
        fields(arguments, "name");
        String name = string(arguments, "name");
        List<String> argv = commands.get(name);
        if (argv == null) throw new ToolException("The requested command name is not configured by the operator");
        Executable executable = executable(argv.getFirst());
        workspace.checkRoot();
        String description = "Run configured command: " + name + "\nWorking directory: " + workspace.root()
                + "\nExact argv (JSON): " + JSON.writeValueAsString(argv)
                + "\nExecutable SHA-256: " + executable.sha256()
                + "\nDeadline: " + commandTimeout.toSeconds() + " seconds"
                + "\n\nThis command runs directly on the host, without an OS sandbox. It can execute workspace code,"
                + " read or change files accessible to your account and access the network. Approve only trusted commands and workspace code."
                + " Model arguments cannot change this configured argv. Provider API credentials are not forwarded.";
        if (description.length() > 65536) throw new ToolException("The complete command cannot fit in an approval");
        check(token);
        boolean allowed = approvals.approve(new RuntimeApproval(call.id(), "commandExecution", description), token);
        check(token);
        if (!allowed) return error("The configured command was denied");
        workspace.checkRoot();
        if (!executable.equals(executable(argv.getFirst()))) return error("The reviewed executable changed; no command was started");
        NativeOwnedProcess owned;
        synchronized (processGate) {
            check(token);
            ProcessBuilder builder = new ProcessBuilder(argv).directory(workspace.root().toFile()).redirectErrorStream(true);
            builder.environment().clear();
            builder.environment().put("PATH", "/usr/bin:/bin");
            builder.environment().put("LANG", "C.UTF-8");
            builder.environment().put("LC_ALL", "C.UTF-8");
            owned = new NativeOwnedProcess(builder.start()); active = owned;
        }
        Process process = owned.process();
        BoundedOutput output = new BoundedOutput(maxOutputChars);
        AtomicBoolean finished = new AtomicBoolean();
        long deadline = System.nanoTime() + commandTimeout.toNanos();
        Thread reader = Thread.ofVirtual().start(() -> output.read(process.getInputStream()));
        Thread watcher = Thread.ofVirtual().start(() -> {
            try {
                while (!finished.get()) {
                    owned.observe();
                    if (closed.get() || token.isCancellationRequested() || System.nanoTime() >= deadline) {
                        owned.stop(CLEANUP_TIMEOUT); return;
                    }
                    Thread.sleep(10);
                }
            } catch (InterruptedException ignored) { }
        });
        boolean interrupted = false;
        try {
            process.getOutputStream().close();
            observer.accept(new EventPayload.RuntimeStarted("native-command-v1", process.pid(), call.id(), "configured-command:" + name));
            while (process.isAlive()) {
                check(token);
                if (System.nanoTime() >= deadline) throw new ToolException("The configured command exceeded its deadline");
                try { process.waitFor(25, TimeUnit.MILLISECONDS); }
                catch (InterruptedException canceled) { interrupted = true; throw new CancellationException("Native command was interrupted"); }
            }
            check(token);
            if (System.nanoTime() >= deadline) throw new ToolException("The configured command exceeded its deadline");
            if (!owned.stop(CLEANUP_TIMEOUT)) throw new RuntimeCleanupException("Native command cleanup was not confirmed; retain the workspace guard");
            try { reader.join(Duration.ofSeconds(1)); }
            catch (InterruptedException canceled) { interrupted = true; throw new CancellationException("Native command output was interrupted"); }
            if (reader.isAlive()) throw new RuntimeCleanupException("Native command output remains open after process cleanup; retain the workspace guard");
            if (output.failed()) throw new ToolException("Native command output could not be read completely");
            int status = process.exitValue();
            return new ToolResult(output.text(), status != 0, status, output.truncated());
        } finally {
            finished.set(true); watcher.interrupt();
            boolean stopped = owned.stop(CLEANUP_TIMEOUT);
            Thread closer = Thread.ofVirtual().start(() -> { try { process.getInputStream().close(); } catch (IOException ignored) { } });
            interrupted |= Thread.interrupted();
            long cleanupDeadline = System.nanoTime() + Duration.ofSeconds(1).toNanos();
            for (Thread thread : List.of(reader, watcher, closer)) {
                while (thread.isAlive() && System.nanoTime() < cleanupDeadline) {
                    try { thread.join(Duration.ofNanos(Math.max(1, cleanupDeadline - System.nanoTime()))); }
                    catch (InterruptedException ignored) { interrupted = true; }
                }
            }
            boolean cleaned = stopped && !reader.isAlive() && !watcher.isAlive() && !closer.isAlive();
            synchronized (processGate) { if (cleaned && active == owned) active = null; }
            if (interrupted) Thread.currentThread().interrupt();
            if (!cleaned) throw new RuntimeCleanupException("Native command and local stream cleanup were not confirmed; retain the workspace guard");
        }
    }

    @Override public void close() {
        closed.set(true);
        synchronized (processGate) {
            if (active != null && !active.stop(CLEANUP_TIMEOUT))
                throw new RuntimeCleanupException("Native command cleanup was not confirmed; retain the workspace guard");
            active = null;
        }
    }

    private void check(CancellationToken token) {
        if (closed.get() || token.isCancellationRequested() || Thread.currentThread().isInterrupted())
            throw new CancellationException("Native tool execution was canceled");
    }
    private static NativeModel.ToolDefinition definition(String name, String description, JsonNode parameters) {
        return new NativeModel.ToolDefinition(name, description, parameters);
    }
    private static ObjectNode schema(String... fields) {
        ObjectNode schema = JSON.createObjectNode().put("type", "object").put("additionalProperties", false);
        var properties = schema.putObject("properties"); var required = schema.putArray("required");
        for (String field : fields) { properties.putObject(field).put("type", "string"); required.add(field); }
        return schema;
    }
    private JsonNode arguments(NativeModel.ToolCall call) throws IOException {
        if (call.id() == null || !call.id().matches("[A-Za-z0-9_-]{1,128}")
                || call.arguments() == null || call.arguments().length() > 131072)
            throw new ToolException("Native tool identity or arguments exceed the supported bounds");
        JsonNode node = JSON.readTree(call.arguments());
        if (node == null || !node.isObject()) throw new ToolException("Native tool arguments must be a JSON object");
        return node;
    }
    private static void fields(JsonNode arguments, String... expected) {
        if (arguments.size() != expected.length) throw new ArgumentSchemaException("Native tool arguments contain unsupported fields");
        for (String field : expected) if (!arguments.has(field) || !arguments.path(field).isTextual())
            throw new ArgumentSchemaException("Native tool arguments require their exact typed fields");
    }
    private static String string(JsonNode node, String name) { return node.path(name).textValue(); }
    private static ToolResult error(String message) { return new ToolResult(message, true, null, false); }
    private static Map<String, List<String>> validateCommands(Map<String, List<String>> supplied) {
        Objects.requireNonNull(supplied);
        if (supplied.size() > 32) throw new IllegalArgumentException("At most 32 native commands may be configured");
        Map<String, List<String>> result = new LinkedHashMap<>();
        supplied.forEach((name, command) -> {
            if (name == null || !name.matches("[A-Za-z0-9_-]{1,64}") || command == null || command.isEmpty()
                    || command.size() > 32) throw new IllegalArgumentException("Invalid configured native command");
            int length = 0;
            for (String argument : command) {
                if (argument == null || argument.length() > 8192 || argument.chars().anyMatch(Character::isISOControl))
                    throw new IllegalArgumentException("Invalid command argument");
                length += argument.length();
            }
            if (length > 16384 || !Path.of(command.getFirst()).isAbsolute())
                throw new IllegalArgumentException("Commands require a fixed absolute executable and bounded argv");
            result.put(name, List.copyOf(command));
        });
        return java.util.Collections.unmodifiableMap(result);
    }
    private static Executable executable(String supplied) throws IOException {
        Path path = Path.of(supplied);
        if (!path.equals(path.normalize()) || !path.equals(path.toRealPath())
                || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || !Files.isExecutable(path)
                || Files.size(path) > 268435456)
            throw new IOException("The configured executable is not a bounded canonical regular executable");
        BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (attributes.fileKey() == null) throw new IOException("Executable identity is unavailable");
        MessageDigest digest = digest();
        try (InputStream stream = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] buffer = new byte[16384]; int count;
            while ((count = stream.read(buffer)) != -1) digest.update(buffer, 0, count);
        }
        BasicFileAttributes after = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.fileKey().equals(after.fileKey()) || attributes.size() != after.size()
                || !attributes.lastModifiedTime().equals(after.lastModifiedTime()))
            throw new IOException("The configured executable changed while inspected");
        return new Executable(path, after.fileKey(), after.size(), after.lastModifiedTime().toMillis(), HexFormat.of().formatHex(digest.digest()));
    }
    private static String sha256(byte[] bytes) { return HexFormat.of().formatHex(digest().digest(bytes)); }
    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private record Executable(Path path, Object key, long size, long modified, String sha256) { }
    public record ToolResult(String content, boolean error, Integer exitCode, boolean truncated) {
        public ToolResult { Objects.requireNonNull(content); }
    }
    public static class ToolException extends RuntimeException {
        public ToolException(String message) { super(message); }
    }
    /** Pure argument-field/value mismatch; never use for authority, resource or protocol failures. */
    static final class ArgumentSchemaException extends ToolException {
        ArgumentSchemaException(String message) { super(message); }
    }
    private static final class BoundedOutput {
        private final int limit;
        private final java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        private boolean truncated;
        private boolean failed;
        BoundedOutput(int characters) { limit = characters; }
        void read(InputStream stream) {
            try {
                byte[] buffer = new byte[4096]; int count;
                while ((count = stream.read(buffer)) != -1) synchronized (this) {
                    int remaining = Math.max(0, limit - bytes.size());
                    bytes.write(buffer, 0, Math.min(count, remaining)); truncated |= count > remaining;
                }
            } catch (IOException failure) { synchronized (this) { failed = true; } }
        }
        synchronized boolean failed() { return failed; }
        synchronized boolean truncated() { return truncated; }
        synchronized String text() { return bytes.toString(StandardCharsets.UTF_8); }
    }
}
