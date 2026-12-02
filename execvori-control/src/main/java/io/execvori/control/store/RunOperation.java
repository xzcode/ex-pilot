package io.execvori.control.store;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** STARTED without a committed result is uncertain; it is never permission to replay an effect. */
public record RunOperation(UUID runId, String operationId, String kind, String description,
                           Status status, Instant startedAt, Instant completedAt) {
    public enum Status { STARTED, COMPLETED }

    public RunOperation {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(startedAt, "startedAt");
        if (operationId == null || !operationId.matches("[A-Za-z0-9._:-]{1,192}")
                || kind == null || !kind.matches("[a-z][a-z0-9_-]{0,31}")
                || description == null || description.isBlank() || description.length() > 2048
                || (status == Status.STARTED) != (completedAt == null)
                || (completedAt != null && completedAt.isBefore(startedAt))) {
            throw new IllegalArgumentException("Invalid persisted operation");
        }
    }
}
