package io.execvori.server;

import io.execvori.runtime.nativeapi.NativeOptions;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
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
        @DefaultValue("262144") int maxContextBytes) {
    public NativeProperties {
        model = model == null ? "" : model;
        commands = commands == null ? Map.of() : commands;
        // Disabled profiles are validated too; enabling cannot silently change the accepted boundary.
        NativeOptions validated = new NativeOptions(enabled, endpoint, model, apiKeyEnvironment, allowLoopbackHttp,
                Duration.ofSeconds(requestTimeoutSeconds), Duration.ofSeconds(runTimeoutSeconds), maxTurns,
                maxToolCalls, maxReportedTokens, maxCompletionTokens, maxRequestBytes, maxResponseBytes,
                maxOutputChars, maxFileBytes, Duration.ofSeconds(commandTimeoutSeconds), commands, maxContextBytes);
        commands = validated.commands();
    }

    NativeOptions options() {
        return new NativeOptions(enabled, endpoint, model, apiKeyEnvironment, allowLoopbackHttp,
                Duration.ofSeconds(requestTimeoutSeconds), Duration.ofSeconds(runTimeoutSeconds), maxTurns,
                maxToolCalls, maxReportedTokens, maxCompletionTokens, maxRequestBytes, maxResponseBytes,
                maxOutputChars, maxFileBytes, Duration.ofSeconds(commandTimeoutSeconds), commands, maxContextBytes);
    }
}
