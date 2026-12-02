package io.execvori.control.store;

import io.execvori.runtime.spi.RuntimeCheckpoint;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Internal persistence record. Public checkpoint views must omit the opaque context content. */
public record RunCheckpoint(UUID runId, long revision, String runtimeId, RuntimeCheckpoint checkpoint,
                            String sha256, Instant createdAt) {
    public RunCheckpoint {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(runtimeId, "runtimeId");
        Objects.requireNonNull(checkpoint, "checkpoint");
        Objects.requireNonNull(createdAt, "createdAt");
        if (revision < 1 || runtimeId.isBlank() || sha256 == null || !sha256.matches("[a-f0-9]{64}")) {
            throw new IllegalArgumentException("Invalid persisted checkpoint metadata");
        }
    }
}
