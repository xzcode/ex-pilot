package io.execvori.server;

import io.execvori.runtime.nativeapi.NativeOptions;
import io.execvori.runtime.nativeapi.NativeContextOptions;
import io.execvori.runtime.nativeapi.McpOptions;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Host-operator settings. API credentials and executable choices never enter a run payload. */
@ConfigurationProperties(prefix = "execvori.native-api")
public record NativeProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("https://api.openai.com/v1/chat/completions") URI endpoint,
        @DefaultValue("") String model,
        @DefaultValue("EX_NATIVE_API_KEY") String apiKeyEnvironment,
        @DefaultValue("false") boolean allowLoopbackHttp,
        @DefaultValue("30") long requestTimeoutSeconds,
        @DefaultValue("300") long runTimeoutSeconds,
        @DefaultValue("8") int maxTurns,
        @DefaultValue("24") int maxToolCalls,
        @DefaultValue("100000") long maxReportedTokens,
        @DefaultValue("4096") int maxCompletionTokens,
        @DefaultValue("1048576") int maxRequestBytes,
        @DefaultValue("2097152") int maxResponseBytes,
        @DefaultValue("65536") int maxOutputChars,
        @DefaultValue("16384") int maxFileBytes,
        @DefaultValue("60") long commandTimeoutSeconds,
        Map<String, List<String>> commands,
        @DefaultValue("262144") int maxContextBytes,
        @DefaultValue Context context,
        @DefaultValue Mcp mcp) {
    public NativeProperties {
        model = model == null ? "" : model;
        commands = commands == null ? Map.of() : commands;
        // Disabled profiles are validated too; enabling cannot silently change the accepted boundary.
        NativeOptions validated = new NativeOptions(enabled, endpoint, model, apiKeyEnvironment, allowLoopbackHttp,
                Duration.ofSeconds(requestTimeoutSeconds), Duration.ofSeconds(runTimeoutSeconds), maxTurns,
                maxToolCalls, maxReportedTokens, maxCompletionTokens, maxRequestBytes, maxResponseBytes,
                maxOutputChars, maxFileBytes, Duration.ofSeconds(commandTimeoutSeconds), commands, maxContextBytes,
                context.options(), mcp.options());
        commands = validated.commands();
    }

    NativeOptions options() {
        return new NativeOptions(enabled, endpoint, model, apiKeyEnvironment, allowLoopbackHttp,
                Duration.ofSeconds(requestTimeoutSeconds), Duration.ofSeconds(runTimeoutSeconds), maxTurns,
                maxToolCalls, maxReportedTokens, maxCompletionTokens, maxRequestBytes, maxResponseBytes,
                maxOutputChars, maxFileBytes, Duration.ofSeconds(commandTimeoutSeconds), commands, maxContextBytes,
                context.options(), mcp.options());
    }

    /** These sources are opt-in host policy, never accepted from a run or a repository manifest. */
    public record Context(@DefaultValue("false") boolean repositoryInstructions,
                          Map<String, NativeContextOptions.SkillPin> skills,
                          @DefaultValue("32") int maxInstructionFiles,
                          @DefaultValue("16384") int maxSourceBytes,
                          @DefaultValue("65536") int maxTotalBytes,
                          @DefaultValue("1024") int maxDirectories,
                          @DefaultValue("32768") int maxEntries) {
        public Context { skills = skills == null ? Map.of() : Map.copyOf(skills); }
        NativeContextOptions options() {
            return new NativeContextOptions(repositoryInstructions, skills, maxInstructionFiles, maxSourceBytes,
                    maxTotalBytes, maxDirectories, maxEntries);
        }
    }

    public record Mcp(Map<String, Server> servers,
                      @DefaultValue("30") long requestTimeoutSeconds,
                      @DefaultValue("262144") int maxMessageBytes,
                      @DefaultValue("64") int maxTools,
                      @DefaultValue("8") int maxPages,
                      @DefaultValue("65536") int maxOutputChars) {
        public Mcp { servers = servers == null ? Map.of() : Map.copyOf(servers); }
        McpOptions options() {
            Map<String, McpOptions.Server> configured = new TreeMap<>();
            servers.forEach((id, server) -> configured.put(id, new McpOptions.Server(
                    server.argv(), server.allowedTools(), server.environment())));
            return new McpOptions(configured, Duration.ofSeconds(requestTimeoutSeconds), maxMessageBytes,
                    maxTools, maxPages, maxOutputChars);
        }
    }

    public record Server(List<String> argv, Set<String> allowedTools, Set<String> environment) {
        public Server {
            argv = argv == null ? List.of() : List.copyOf(argv);
            allowedTools = allowedTools == null ? Set.of() : Set.copyOf(allowedTools);
            environment = environment == null ? Set.of() : Set.copyOf(environment);
        }
    }
}
