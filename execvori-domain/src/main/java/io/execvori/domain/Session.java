package io.execvori.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Logical session metadata; provider-specific resume handles belong to the adapter. */
public record Session(UUID id, UUID projectId, String runtimeId, Instant createdAt) {
    public Session {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(projectId, "projectId");
        if (runtimeId == null || runtimeId.isBlank()) {
            throw new IllegalArgumentException("Runtime id must not be blank");
        }
        Objects.requireNonNull(createdAt, "createdAt");
    }
}
