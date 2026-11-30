package io.execvori.domain;

import java.util.Objects;
import java.util.UUID;

/** Durable attempt input; retry linkage never reopens the previous attempt. */
public record ManagedRun(Run run, String prompt, String scenario, UUID previousRunId) {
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
