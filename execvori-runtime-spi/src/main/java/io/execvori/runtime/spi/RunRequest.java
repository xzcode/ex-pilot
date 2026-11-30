package io.execvori.runtime.spi;

import java.util.Objects;
import java.util.UUID;

public record RunRequest(UUID runId, String prompt) {
    public RunRequest {
        Objects.requireNonNull(runId, "runId");
        if (prompt == null || prompt.isBlank()) {
            throw new IllegalArgumentException("Prompt must not be blank");
        }
    }
}
