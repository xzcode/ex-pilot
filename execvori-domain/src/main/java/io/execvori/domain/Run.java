package io.execvori.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** An immutable run snapshot, independent of transport and persistence. */
public record Run(UUID id, UUID sessionId, RunState state, Instant createdAt, Instant updatedAt) {
    public Run {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (updatedAt.isBefore(createdAt)) {
            throw new IllegalArgumentException("updatedAt must not precede createdAt");
        }
    }

    public static Run queued(UUID id, UUID sessionId, Instant now) {
        return new Run(id, sessionId, RunState.QUEUED, now, now);
    }

    public Run transitionTo(RunState next, Instant now) {
        Objects.requireNonNull(now, "now");
        if (!state.canTransitionTo(next)) {
            throw new IllegalStateException("Invalid run transition: " + state + " -> " + next);
        }
        if (now.isBefore(updatedAt)) {
            throw new IllegalArgumentException("Transition timestamp must not move backwards");
        }
        return new Run(id, sessionId, next, createdAt, now);
    }
}
