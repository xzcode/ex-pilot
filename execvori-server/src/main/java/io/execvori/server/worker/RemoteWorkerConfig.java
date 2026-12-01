package io.execvori.server.worker;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.execvori.control.remote.RemoteProtocol.Workspace;
import io.execvori.runtime.nativeapi.NativeOptions;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Operator-owned worker configuration. Remote requests cannot alter this authority. */
public record RemoteWorkerConfig(URI controller, String serverCertificateSha256,
        boolean allowLoopbackHttp, Path stateDirectory, Path enrollmentTokenFile,
        Map<String, WorkspaceConfig> workspaces, NativeOptions nativeOptions) {
    static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .enable(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .registerModule(new JavaTimeModule());

    public record WorkspaceConfig(String id, Path path, String fileKey, List<String> runtimes) {
        public WorkspaceConfig {
            runtimes = List.copyOf(runtimes);
        }
        public void verify() throws IOException {
            BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isDirectory() || attributes.isSymbolicLink() || !path.equals(path.toRealPath())
                    || !fileKey.equals(workspaceIdentity(attributes, runtimes))) {
                throw new IOException("A configured worker workspace changed identity; inspect it before reconfiguration");
            }
        }
        public Workspace advertised() { return new Workspace(id, path.toString(), runtimes); }
    }

    public RemoteWorkerConfig {
        workspaces = Map.copyOf(workspaces);
    }

    public static RemoteWorkerConfig read(Path path) throws IOException {
        if (!path.isAbsolute()) throw new IllegalArgumentException("The Worker configuration path must be absolute");
        Path configurationFile = path.toRealPath();
        JsonNode root = JSON.readTree(PrivateWorkerFiles.readBounded(path, 65_536));
        object(root, Set.of("controller", "serverCertificateSha256", "allowLoopbackHttp", "stateDirectory",
                "enrollmentTokenFile", "workspaces", "nativeApi"));
        URI controller = URI.create(text(root, "controller", null));
        boolean fixture = flag(root, "allowLoopbackHttp", false);
        String host = controller.getHost();
        boolean loopback = Set.of("127.0.0.1", "::1", "[::1]").contains(host == null ? "" : host);
        if (host == null || !controller.isAbsolute() || controller.getRawUserInfo() != null
                || controller.getRawQuery() != null || controller.getRawFragment() != null
                || controller.getPort() == 0 || controller.getPort() > 65535
                || !(controller.getRawPath().isEmpty() || controller.getRawPath().equals("/"))
                || !(controller.getScheme().equals("https") || (controller.getScheme().equals("http") && fixture && loopback))) {
            throw new IllegalArgumentException("Worker controller requires an HTTPS origin, or explicit numeric-loopback HTTP for fixtures");
        }
        String pin = text(root, "serverCertificateSha256", "").toLowerCase(java.util.Locale.ROOT);
        if (controller.getScheme().equals("https") && !pin.matches("[a-f0-9]{64}")) {
            throw new IllegalArgumentException("HTTPS requires the reviewed server certificate SHA-256 fingerprint");
        }
        Path state = absolute(text(root, "stateDirectory", null));
        String enrollment = text(root, "enrollmentTokenFile", "");
        Path token = enrollment.isEmpty() ? null : absolute(enrollment);
        Path tokenIdentity = token == null ? null : Files.exists(token, LinkOption.NOFOLLOW_LINKS)
                ? token.toRealPath() : token.getParent().toRealPath().resolve(token.getFileName());
        JsonNode configured = root.get("workspaces");
        if (configured == null || !configured.isObject() || configured.isEmpty() || configured.size() > 64) {
            throw new IllegalArgumentException("Configure 1..64 explicitly authorized worker workspaces");
        }
        Map<String, WorkspaceConfig> workspaces = new LinkedHashMap<>();
        configured.fields().forEachRemaining(entry -> {
            if (!entry.getKey().matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) {
                throw new IllegalArgumentException("Invalid worker workspace alias");
            }
            JsonNode value = entry.getValue();
            object(value, Set.of("path", "runtimes"));
            try {
                Path requested = absolute(text(value, "path", null));
                Path canonical = requested.toRealPath();
                BasicFileAttributes attributes = Files.readAttributes(canonical, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!attributes.isDirectory() || attributes.isSymbolicLink() || canonical.getParent() == null
                        || !requested.equals(canonical)) {
                    throw new IllegalArgumentException("Workspaces require existing canonical non-root directories without symbolic-link aliases");
                }
                if (canonical.startsWith(state) || state.startsWith(canonical)) {
                    throw new IllegalArgumentException("Worker private state and authorized workspaces must be separate, non-overlapping directories");
                }
                if (configurationFile.startsWith(canonical) || (tokenIdentity != null && tokenIdentity.startsWith(canonical))) {
                    throw new IllegalArgumentException("Worker configuration and enrollment secrets must be outside every authorized workspace");
                }
                for (WorkspaceConfig existing : workspaces.values()) {
                    if (canonical.startsWith(existing.path()) || existing.path().startsWith(canonical)) {
                        throw new IllegalArgumentException("Worker workspace aliases must not overlap");
                    }
                }
                JsonNode profiles = value.get("runtimes");
                if (profiles == null || !profiles.isArray() || profiles.isEmpty() || profiles.size() > 2) {
                    throw new IllegalArgumentException("Each workspace explicitly lists its stub/native-api runtime profiles");
                }
                List<String> runtimes = new ArrayList<>();
                for (JsonNode profile : profiles) {
                    if (!profile.isTextual() || !Set.of("stub", "native-api").contains(profile.textValue())
                            || runtimes.contains(profile.textValue())) {
                        throw new IllegalArgumentException("Only unique stub/native-api profiles are supported by this Worker");
                    }
                    runtimes.add(profile.textValue());
                }
                workspaces.put(entry.getKey(), new WorkspaceConfig(entry.getKey(), canonical, workspaceIdentity(attributes, runtimes), runtimes));
            } catch (IOException error) {
                throw new IllegalArgumentException("Worker workspace is inaccessible", error);
            }
        });
        NativeOptions nativeOptions = root.has("nativeApi") ? nativeOptions(root.get("nativeApi")) : NativeOptions.disabled();
        if (workspaces.values().stream().anyMatch(workspace -> workspace.runtimes().contains("native-api")) && !nativeOptions.enabled()) {
            throw new IllegalArgumentException("A native-api workspace requires an explicitly enabled nativeApi profile");
        }
        return new RemoteWorkerConfig(controller, pin, fixture, state, token, workspaces, nativeOptions);
    }

    static String workspaceIdentity(BasicFileAttributes attributes, List<String> runtimes) throws IOException {
        Object key = attributes.fileKey();
        if (key != null) return "file-key:" + key;
        // The portable stub has no file/tool execution authority. This fallback must not authorize writable profiles.
        if (!runtimes.equals(List.of("stub"))) {
            throw new IOException("A non-stub Worker workspace requires a stable filesystem identity");
        }
        return "stub-only:" + attributes.creationTime();
    }

    private static NativeOptions nativeOptions(JsonNode node) {
        object(node, Set.of("enabled", "endpoint", "model", "apiKeyEnvironment", "allowLoopbackHttp", "requestTimeoutSeconds",
                "runTimeoutSeconds", "maxTurns", "maxToolCalls", "maxReportedTokens", "maxCompletionTokens", "maxRequestBytes",
                "maxResponseBytes", "maxOutputChars", "maxFileBytes", "commandTimeoutSeconds", "commands", "maxContextBytes"));
        Map<String, List<String>> commands = new LinkedHashMap<>();
        JsonNode input = node.get("commands");
        if (input != null) {
            if (!input.isObject()) throw new IllegalArgumentException("commands must be an object of fixed argv arrays");
            input.fields().forEachRemaining(entry -> {
                if (!entry.getValue().isArray()) throw new IllegalArgumentException("Command argv must be an array");
                List<String> argv = new ArrayList<>();
                entry.getValue().forEach(item -> {
                    if (!item.isTextual()) throw new IllegalArgumentException("Command arguments must be strings");
                    argv.add(item.textValue());
                });
                commands.put(entry.getKey(), argv);
            });
        }
        return new NativeOptions(flag(node, "enabled", false),
                URI.create(text(node, "endpoint", "https://api.openai.com/v1/chat/completions")),
                text(node, "model", ""), text(node, "apiKeyEnvironment", "EX_NATIVE_API_KEY"),
                flag(node, "allowLoopbackHttp", false), Duration.ofSeconds(number(node, "requestTimeoutSeconds", 30)),
                Duration.ofSeconds(number(node, "runTimeoutSeconds", 300)), number(node, "maxTurns", 8),
                number(node, "maxToolCalls", 24), number(node, "maxReportedTokens", 100_000),
                number(node, "maxCompletionTokens", 4096), number(node, "maxRequestBytes", 1_048_576),
                number(node, "maxResponseBytes", 2_097_152), number(node, "maxOutputChars", 65_536),
                number(node, "maxFileBytes", 16_384), Duration.ofSeconds(number(node, "commandTimeoutSeconds", 60)),
                commands, number(node, "maxContextBytes", 262_144));
    }

    static void object(JsonNode value, Set<String> fields) {
        if (value == null || !value.isObject()) throw new IllegalArgumentException("A JSON configuration object is required");
        value.fieldNames().forEachRemaining(field -> {
            if (!fields.contains(field)) throw new IllegalArgumentException("Unknown configuration field: " + field);
        });
    }

    private static String text(JsonNode value, String field, String fallback) {
        JsonNode item = value.get(field);
        if (item == null && fallback != null) return fallback;
        if (item == null || !item.isTextual() || item.textValue().length() > 8192
                || item.textValue().chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid text configuration: " + field);
        }
        return item.textValue();
    }

    private static boolean flag(JsonNode value, String field, boolean fallback) {
        JsonNode item = value.get(field);
        if (item == null) return fallback;
        if (!item.isBoolean()) throw new IllegalArgumentException("Invalid boolean configuration: " + field);
        return item.booleanValue();
    }

    private static int number(JsonNode value, String field, int fallback) {
        JsonNode item = value.get(field);
        if (item == null) return fallback;
        if (!item.isIntegralNumber() || !item.canConvertToInt()) throw new IllegalArgumentException("Invalid integer configuration: " + field);
        return item.intValue();
    }

    private static Path absolute(String value) {
        Path path = Path.of(value);
        if (!path.isAbsolute() || path.normalize().getParent() == null) {
            throw new IllegalArgumentException("Worker paths must be absolute non-root paths");
        }
        return path.normalize();
    }
}
