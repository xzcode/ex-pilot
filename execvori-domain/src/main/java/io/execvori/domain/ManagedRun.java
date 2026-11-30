package io.execvori.domain;

import java.util.Objects;
import java.util.UUID;
import java.time.Instant;

/** Durable attempt input; retry linkage never reopens the previous attempt. */
public record ManagedRun(Run run, String prompt, String scenario, UUID previousRunId,
                         Instant cancellationRequestedAt) {
    public ManagedRun(Run run, String prompt, String scenario, UUID previousRunId) {
        this(run, prompt, scenario, previousRunId, null);
    }
    public ManagedRun {
        Objects.requireNonNull(run, "run");
        if (prompt == null || prompt.isBlank()) {
            throw new IllegalArgumentException("Prompt must not be blank");
        }
        if (scenario == null || scenario.isBlank()) {
            throw new IllegalArgumentException("Scenario must not be blank");
        }
        if (run.id().equals(previousRunId)) {
            throw new IllegalArgumentException("An attempt cannot retry itself");
        }
    }
}
