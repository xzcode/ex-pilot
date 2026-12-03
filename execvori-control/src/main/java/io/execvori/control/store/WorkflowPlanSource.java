package io.execvori.control.store;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Exact reviewed model output and allocation identities, committed with the entire workflow. */
public record WorkflowPlanSource(UUID sourceRunId, String sourceSha256, String planSha256, Instant reviewedAt) {
    public WorkflowPlanSource {
        Objects.requireNonNull(sourceRunId, "sourceRunId");
        Objects.requireNonNull(reviewedAt, "reviewedAt");
        if (sourceSha256 == null || !sourceSha256.matches("[a-f0-9]{64}")
                || planSha256 == null || !planSha256.matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("Planner source and reviewed allocation require SHA-256 identities");
    }
}
