package io.execvori.runtime.codex;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/** Operator configuration only. Neither executable nor arguments may come from a task prompt. */
public record CodexOptions(boolean enabled, String executable, List<String> arguments, String model,
                           Duration startupTimeout, Duration runTimeout, int maxOutputChars) {
    public CodexOptions {
        if (executable == null || executable.isBlank() || executable.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Codex executable must be one executable name or path");
        }
        arguments = List.copyOf(Objects.requireNonNull(arguments, "arguments"));
        if (arguments.stream().anyMatch(argument -> argument.indexOf('\0') >= 0)) {
            throw new IllegalArgumentException("Process arguments must not contain NUL");
        }
        if (model != null && (model.isBlank() || model.length() > 200 || model.indexOf('\0') >= 0)) {
            throw new IllegalArgumentException("Model must be absent or a nonblank identifier of at most 200 characters");
        }
        checkDuration(startupTimeout, 300, "startupTimeout");
        checkDuration(runTimeout, 86400, "runTimeout");
        if (maxOutputChars < 1024 || maxOutputChars > 16 * 1024 * 1024) {
            throw new IllegalArgumentException("maxOutputChars must be between 1024 and 16777216");
        }
    }

    public CodexOptions(boolean enabled, String executable, String model,
                        Duration startupTimeout, Duration runTimeout, int maxOutputChars) {
        this(enabled, executable, List.of(), model, startupTimeout, runTimeout, maxOutputChars);
    }

    private static void checkDuration(Duration value, long maximumSeconds, String name) {
        Objects.requireNonNull(value, name);
        if (value.compareTo(Duration.ofSeconds(1)) < 0 || value.compareTo(Duration.ofSeconds(maximumSeconds)) > 0) {
            throw new IllegalArgumentException(name + " must be between 1 and " + maximumSeconds + " seconds");
        }
    }
}
