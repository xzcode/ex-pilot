package io.execvori.runtime.external;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/** Operator settings only; no executable, argv, or policy is accepted from a run request. */
public record ExternalOptions(boolean enabled, String executable, List<String> arguments, String model,
                              Duration startupTimeout, Duration runTimeout, int maxOutputChars) {
    public ExternalOptions {
        if (executable == null || executable.isBlank() || executable.indexOf('\0') >= 0)
            throw new IllegalArgumentException("A valid provider executable is required");
        arguments = List.copyOf(arguments == null ? List.of() : arguments);
        if (arguments.stream().anyMatch(value -> value.indexOf('\0') >= 0))
            throw new IllegalArgumentException("Provider arguments must not contain NUL");
        model = model == null || model.isBlank() ? null : model;
        Objects.requireNonNull(startupTimeout); Objects.requireNonNull(runTimeout);
        if (startupTimeout.compareTo(Duration.ofSeconds(1)) < 0 || startupTimeout.compareTo(Duration.ofMinutes(5)) > 0
                || runTimeout.compareTo(Duration.ofSeconds(1)) < 0 || runTimeout.compareTo(Duration.ofDays(1)) > 0
                || maxOutputChars < 1024 || maxOutputChars > 16_777_216)
            throw new IllegalArgumentException("Invalid provider deadline or output bound");
    }
}
