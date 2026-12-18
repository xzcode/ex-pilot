package io.execvori.runtime.exagent;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;

/** Trusted host configuration for a separate EX Agent service. No model or tool can change it. */
public record ExAgentOptions(boolean enabled, URI endpoint, String tokenEnvironment,
                             String connection, String profile, Duration requestTimeout,
                             Duration runTimeout, int maxResponseBytes, int maxOutputChars) {
    public ExAgentOptions {
        Objects.requireNonNull(endpoint, "endpoint");
        String host = endpoint.getHost();
        boolean numericLoopback = "127.0.0.1".equals(host) || "[::1]".equals(host) || "::1".equals(host);
        if (!numericLoopback || !("http".equals(endpoint.getScheme()) || "https".equals(endpoint.getScheme()))
                || endpoint.getRawUserInfo() != null || endpoint.getRawQuery() != null || endpoint.getRawFragment() != null
                || endpoint.getPort() == 0 || endpoint.getPort() > 65535
                || !("".equals(endpoint.getPath()) || "/".equals(endpoint.getPath()))) {
            throw new IllegalArgumentException("EX Agent API requires a numeric-loopback HTTP(S) origin without credentials, query or path");
        }
        endpoint = URI.create(endpoint.toString().replaceAll("/+$", "") + "/");
        if (tokenEnvironment == null || !tokenEnvironment.matches("[A-Za-z_][A-Za-z0-9_]{0,127}"))
            throw new IllegalArgumentException("EX Agent credentials require an environment variable name");
        if (connection == null || !connection.matches("[A-Za-z0-9_.-]{1,128}"))
            throw new IllegalArgumentException("EX Agent connection must be a host-configured identifier");
        if (!java.util.Set.of("basic", "coding", "office").contains(profile))
            throw new IllegalArgumentException("Unsupported EX Agent profile");
        bounded(requestTimeout, Duration.ofMinutes(5));
        bounded(runTimeout, Duration.ofDays(1));
        if (maxResponseBytes < 4096 || maxResponseBytes > 8 * 1024 * 1024
                || maxOutputChars < 1024 || maxOutputChars > 262144)
            throw new IllegalArgumentException("EX Agent response bounds are invalid");
    }

    private static void bounded(Duration duration, Duration max) {
        if (duration == null || duration.isNegative() || duration.isZero() || duration.compareTo(max) > 0)
            throw new IllegalArgumentException("EX Agent timeout is outside its supported bounds");
    }

    public static ExAgentOptions disabled() {
        return new ExAgentOptions(false, URI.create("http://127.0.0.1:7871/"), "EX_AGENT_SERVICE_TOKEN",
                "mock", "coding", Duration.ofSeconds(30), Duration.ofMinutes(10), 2097152, 65536);
    }
}
