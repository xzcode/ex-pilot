package io.execvori.server;

import io.execvori.runtime.external.ExternalOptions;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Host-operator provider configuration; never accepted through the browser run payload. */
@ConfigurationProperties(prefix = "execvori.providers")
public record ExternalRuntimeProperties(@DefaultValue Provider claude, @DefaultValue Provider opencode) {
    public record Provider(@DefaultValue("false") boolean enabled,
                           @DefaultValue("") String executable,
                           List<String> arguments,
                           @DefaultValue("") String model,
                           @DefaultValue("30") long startupTimeoutSeconds,
                           @DefaultValue("300") long runTimeoutSeconds,
                           @DefaultValue("65536") int maxOutputChars) {
        public Provider {
            arguments = arguments == null ? List.of() : List.copyOf(arguments);
            executable = executable == null ? "" : executable;
            model = model == null ? "" : model;
            // Validate disabled settings too, so enabling never discovers an invalid deadline.
            new ExternalOptions(enabled, executable.isBlank() ? "provider" : executable, arguments, model,
                    Duration.ofSeconds(startupTimeoutSeconds), Duration.ofSeconds(runTimeoutSeconds), maxOutputChars);
        }
        ExternalOptions options(String defaultExecutable) {
            return new ExternalOptions(enabled, executable.isBlank() ? defaultExecutable : executable, arguments, model,
                    Duration.ofSeconds(startupTimeoutSeconds), Duration.ofSeconds(runTimeoutSeconds), maxOutputChars);
        }
    }
}
