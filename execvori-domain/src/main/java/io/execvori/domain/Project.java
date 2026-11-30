package io.execvori.domain;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Project metadata. Normalization is not an authorization or sandbox check. */
public record Project(UUID id, String name, Path workspace, Instant createdAt) {
    public Project {
        Objects.requireNonNull(id, "id");
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Project name must not be blank");
        }
        Objects.requireNonNull(workspace, "workspace");
        if (!workspace.isAbsolute()) {
            throw new IllegalArgumentException("Project workspace must be an absolute path");
        }
        workspace = workspace.normalize();
        Objects.requireNonNull(createdAt, "createdAt");
    }
}
