package io.execvori.runtime.nativeapi;

import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Operator-owned local MCP launch policy. It contains environment names, never their values. */
public record McpOptions(Map<String, Server> servers, Duration requestTimeout, int maxMessageBytes,
                         int maxTools, int maxPages, int maxOutputChars) {
    public McpOptions {
        Objects.requireNonNull(requestTimeout, "requestTimeout");
        if (requestTimeout.compareTo(Duration.ofSeconds(1)) < 0
                || requestTimeout.compareTo(Duration.ofMinutes(5)) > 0
                || maxMessageBytes < 1024 || maxMessageBytes > 1_048_576
                || maxTools < 1 || maxTools > 64 || maxPages < 1 || maxPages > 16
                || maxOutputChars < 256 || maxOutputChars > 1_048_576)
            throw new IllegalArgumentException("Invalid bounded MCP transport settings");
        TreeMap<String, Server> copied = new TreeMap<>();
        if (servers != null) servers.forEach((name, server) -> {
            if (name == null || !name.matches("[a-z][a-z0-9_-]{0,19}") || server == null)
                throw new IllegalArgumentException("MCP server identifiers require 1-20 lowercase ASCII characters");
            copied.put(name, server);
        });
        if (copied.size() > 8) throw new IllegalArgumentException("At most eight local MCP servers can be configured");
        servers = Collections.unmodifiableMap(copied);
    }

    /** No MCP program is configured by default. */
    public static McpOptions defaults() {
        return new McpOptions(Map.of(), Duration.ofSeconds(30), 262_144, 64, 8, 65_536);
    }

    public record Server(List<String> argv, Set<String> allowedTools, Set<String> environment) {
        public Server {
            if (argv == null || argv.isEmpty() || argv.size() > 32)
                throw new IllegalArgumentException("MCP servers require fixed nonempty argv");
            argv = List.copyOf(argv);
            long count = 0;
            for (String argument : argv) {
                if (argument.length() > 8192 || argument.chars().anyMatch(Character::isISOControl)
                        || !StandardCharsets.UTF_8.newEncoder().canEncode(argument))
                    throw new IllegalArgumentException("MCP argv must contain bounded printable arguments");
                count += argument.length();
            }
            if (count > 16_384 || !Path.of(argv.getFirst()).isAbsolute())
                throw new IllegalArgumentException("MCP argv requires an absolute executable and bounded fixed arguments");
            if (allowedTools == null || allowedTools.isEmpty() || allowedTools.size() > 64)
                throw new IllegalArgumentException("Every MCP server requires an explicit nonempty tool allowlist");
            TreeSet<String> tools = new TreeSet<>();
            for (String name : allowedTools) {
                if (name == null || !name.matches("[A-Za-z0-9_.-]{1,128}"))
                    throw new IllegalArgumentException("Invalid MCP tool allowlist name");
                tools.add(name);
            }
            allowedTools = Collections.unmodifiableSet(tools);
            TreeSet<String> names = new TreeSet<>();
            if (environment != null) for (String name : environment) {
                if (name == null || !name.matches("[A-Za-z_][A-Za-z0-9_]{0,127}"))
                    throw new IllegalArgumentException("MCP environment entries must name variables, not contain values");
                names.add(name);
            }
            if (names.size() > 16) throw new IllegalArgumentException("At most sixteen explicit MCP environment names are supported");
            environment = Collections.unmodifiableSet(names);
        }
    }
}
