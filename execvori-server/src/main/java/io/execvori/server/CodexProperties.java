package io.execvori.server;

import io.execvori.runtime.codex.CodexOptions;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Operator-only settings. These values cannot be supplied in a run's HTTP request. */
@ConfigurationProperties(prefix = "execvori.codex")
public record CodexProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("codex") String executable,
        List<String> arguments,
        @DefaultValue("") String model,
        @DefaultValue("20") long startupTimeoutSeconds,
        @DefaultValue("300") long runTimeoutSeconds,
        @DefaultValue("65536") int maxOutputChars) {
    public CodexProperties {
        if (executable == null || executable.isBlank() || executable.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("execvori.codex.executable must identify a program");
        }
        arguments = arguments == null ? List.of() : List.copyOf(arguments);
        if (arguments.stream().anyMatch(argument -> argument.indexOf('\0') >= 0)) {
            throw new IllegalArgumentException("execvori.codex.arguments must not contain NUL characters");
        }
        model = model == null ? "" : model;
        if (startupTimeoutSeconds < 1 || startupTimeoutSeconds > 300) {
            throw new IllegalArgumentException("execvori.codex.startup-timeout-seconds must be 1..300");
        }
        if (runTimeoutSeconds < 1 || runTimeoutSeconds > 86400) {
            throw new IllegalArgumentException("execvori.codex.run-timeout-seconds must be 1..86400");
        }
        if (maxOutputChars < 1024 || maxOutputChars > 16_777_216) {
            throw new IllegalArgumentException("execvori.codex.max-output-chars must be 1024..16777216");
        }
    }

    CodexOptions options() {
        return new CodexOptions(enabled, executable, arguments, model.isBlank() ? null : model, Duration.ofSeconds(startupTimeoutSeconds),
                Duration.ofSeconds(runTimeoutSeconds), maxOutputChars);
    }
}
