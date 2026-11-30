package io.execvori.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** One explicit approval request; canceled/recovered attempts expire pending requests. */
public record Approval(UUID id, UUID runId, String description, ApprovalStatus status,
                       Instant createdAt, Instant resolvedAt) {
    public Approval {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        if (description == null || description.isBlank()) {
            throw new IllegalArgumentException("Approval description must not be blank");
        }
        if ((status == ApprovalStatus.PENDING) != (resolvedAt == null)) {
            throw new IllegalArgumentException("Only pending approvals may have no resolution time");
        }
        if (resolvedAt != null && resolvedAt.isBefore(createdAt)) {
            throw new IllegalArgumentException("Approval resolution must not precede its creation");
        }
    }
}
