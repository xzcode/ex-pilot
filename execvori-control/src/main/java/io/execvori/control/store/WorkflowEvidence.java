package io.execvori.control.store;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Retained verification report; its checksum covers the exact UTF-8 content. */
public record WorkflowEvidence(UUID workflowId, String content, String sha256, Instant createdAt) {
    public WorkflowEvidence {
        Objects.requireNonNull(workflowId, "workflowId");
        Objects.requireNonNull(content, "content");
        Objects.requireNonNull(createdAt, "createdAt");
        if (sha256 == null || !sha256.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("Evidence requires SHA-256");
    }
}
