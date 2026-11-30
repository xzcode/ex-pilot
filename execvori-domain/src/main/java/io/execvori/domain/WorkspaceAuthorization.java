package io.execvori.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Explicit local execution grant. An ungranted project may have no update timestamp. */
public record WorkspaceAuthorization(UUID projectId, String workspace, boolean authorized, Instant updatedAt) {
    public WorkspaceAuthorization {
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(workspace, "workspace");
        if (authorized && updatedAt == null) throw new IllegalArgumentException("A grant requires a timestamp");
    }
}
