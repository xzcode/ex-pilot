package io.execvori.runtime.nativeapi;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Host-operator settings. Credentials themselves are never configuration records or run inputs. */
public record NativeOptions(boolean enabled, URI endpoint, String model, String apiKeyEnvironment,
                            boolean allowLoopbackHttp, Duration requestTimeout, Duration runTimeout,
                            int maxTurns, int maxToolCalls, long maxReportedTokens, int maxCompletionTokens,
                            int maxRequestBytes, int maxResponseBytes, int maxOutputChars, int maxFileBytes,
                            Duration commandTimeout, Map<String, List<String>> commands, int maxContextBytes,
                            NativeContextOptions context, McpOptions mcp) {
    public NativeOptions {
        context = context == null ? NativeContextOptions.defaults() : context;
        mcp = mcp == null ? McpOptions.defaults() : mcp;
        Objects.requireNonNull(endpoint, "endpoint");
        String host = endpoint.getHost();
        boolean loopback = isNumericLoopback(host);
        if (!endpoint.isAbsolute() || host == null || host.isBlank() || endpoint.toString().length() > 2048
                || endpoint.getRawUserInfo() != null || endpoint.getRawQuery() != null || endpoint.getRawFragment() != null
                || endpoint.getPort() == 0 || endpoint.getPort() > 65535 || endpoint.getPath() == null
                || endpoint.getPath().isBlank()
                || !("https".equals(endpoint.getScheme()) || ("http".equals(endpoint.getScheme()) && allowLoopbackHttp && loopback))) {
            throw new IllegalArgumentException("Native endpoint requires HTTPS without userinfo/query/fragment, or explicitly allowed numeric-loopback HTTP");
        }
        model = model == null ? "" : model.strip();
        if ((enabled && model.isBlank()) || model.length() > 256 || hasControl(model)) {
            throw new IllegalArgumentException("An enabled native runtime requires a bounded model identifier");
        }
        apiKeyEnvironment = apiKeyEnvironment == null ? "" : apiKeyEnvironment.strip();
        if (!apiKeyEnvironment.isEmpty() && !apiKeyEnvironment.matches("[A-Za-z_][A-Za-z0-9_]{0,127}")) {
            throw new IllegalArgumentException("API key configuration must name an environment variable");
        }
        if (apiKeyEnvironment.isEmpty() && !(allowLoopbackHttp && loopback && "http".equals(endpoint.getScheme()))) {
            throw new IllegalArgumentException("A non-fixture native endpoint requires an API key environment variable name");
        }
        deadline(requestTimeout, Duration.ofMinutes(5), "requestTimeout");
        deadline(runTimeout, Duration.ofDays(1), "runTimeout");
        deadline(commandTimeout, Duration.ofHours(1), "commandTimeout");
        if (maxTurns < 1 || maxTurns > 64 || maxToolCalls < 1 || maxToolCalls > 256
                || maxReportedTokens < 1 || maxReportedTokens > 10_000_000
                || maxCompletionTokens < 1 || maxCompletionTokens > 32_768
                || maxRequestBytes < 1024 || maxRequestBytes > 4_194_304
                || maxResponseBytes < 1024 || maxResponseBytes > 8_388_608
                || maxOutputChars < 1024 || maxOutputChars > 1_048_576
                || maxFileBytes < 1 || maxFileBytes > 16_384
                || maxContextBytes < 1024 || maxContextBytes > maxRequestBytes) {
            throw new IllegalArgumentException("Native budgets exceed the supported bounds");
        }
        Map<String, List<String>> copied = new LinkedHashMap<>();
        if (commands != null) commands.forEach((name, arguments) -> {
            if (name == null || !name.matches("[A-Za-z0-9_-]{1,64}") || arguments == null
                    || arguments.isEmpty() || arguments.size() > 32) {
                throw new IllegalArgumentException("Named commands require a bounded name and fixed argv");
            }
            List<String> argv = List.copyOf(arguments);
            long size = 0;
            for (String argument : argv) {
                if (argument.length() > 8192 || hasControl(argument)) {
                    throw new IllegalArgumentException("Configured command arguments must be bounded printable values");
                }
                size += argument.length();
            }
            if (size > 16_384 || !Path.of(argv.getFirst()).isAbsolute()) {
                throw new IllegalArgumentException("Named commands require an absolute executable and bounded fixed argv");
            }
            copied.put(name, argv);
        });
        if (copied.size() > 32) throw new IllegalArgumentException("At most 32 named commands can be configured");
        commands = Map.copyOf(copied);
    }

    /** M5 callers retain the original, extension-free authority unless explicitly configured. */
    public NativeOptions(boolean enabled, URI endpoint, String model, String apiKeyEnvironment,
                         boolean allowLoopbackHttp, Duration requestTimeout, Duration runTimeout,
                         int maxTurns, int maxToolCalls, long maxReportedTokens, int maxCompletionTokens,
                         int maxRequestBytes, int maxResponseBytes, int maxOutputChars, int maxFileBytes,
                         Duration commandTimeout, Map<String, List<String>> commands, int maxContextBytes) {
        this(enabled, endpoint, model, apiKeyEnvironment, allowLoopbackHttp, requestTimeout, runTimeout,
                maxTurns, maxToolCalls, maxReportedTokens, maxCompletionTokens, maxRequestBytes,
                maxResponseBytes, maxOutputChars, maxFileBytes, commandTimeout, commands, maxContextBytes,
                NativeContextOptions.defaults(), McpOptions.defaults());
    }

    /** Source-compatible M4 settings receive a bounded deterministic compaction budget. */
    public NativeOptions(boolean enabled, URI endpoint, String model, String apiKeyEnvironment,
                         boolean allowLoopbackHttp, Duration requestTimeout, Duration runTimeout,
                         int maxTurns, int maxToolCalls, long maxReportedTokens, int maxCompletionTokens,
                         int maxRequestBytes, int maxResponseBytes, int maxOutputChars, int maxFileBytes,
                         Duration commandTimeout, Map<String, List<String>> commands) {
        this(enabled, endpoint, model, apiKeyEnvironment, allowLoopbackHttp, requestTimeout, runTimeout,
                maxTurns, maxToolCalls, maxReportedTokens, maxCompletionTokens, maxRequestBytes,
                maxResponseBytes, maxOutputChars, maxFileBytes, commandTimeout, commands,
                Math.min(262_144, maxRequestBytes));
    }

    public static NativeOptions disabled() {
        return new NativeOptions(false, URI.create("https://api.openai.com/v1/chat/completions"), "",
                "EX_NATIVE_API_KEY", false, Duration.ofSeconds(30), Duration.ofSeconds(300),
                8, 24, 100_000, 4096, 1_048_576, 2_097_152, 65_536, 16_384,
                Duration.ofSeconds(60), Map.of());
    }

    public boolean isLoopbackFixture() {
        return allowLoopbackHttp && "http".equals(endpoint.getScheme()) && isNumericLoopback(endpoint.getHost());
    }

    private static boolean isNumericLoopback(String host) {
        return "127.0.0.1".equals(host) || "[::1]".equals(host) || "::1".equals(host);
    }

    private static boolean hasControl(String value) {
        return value.chars().anyMatch(character -> Character.isISOControl(character));
    }

    private static void deadline(Duration value, Duration maximum, String name) {
        Objects.requireNonNull(value, name);
        if (value.compareTo(Duration.ofSeconds(1)) < 0 || value.compareTo(maximum) > 0) {
            throw new IllegalArgumentException("Invalid native " + name);
        }
    }
}
