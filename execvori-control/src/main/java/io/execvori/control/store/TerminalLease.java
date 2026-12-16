package io.execvori.control.store;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Durable local-operator workspace ownership. Never a queued command or model session. */
public record TerminalLease(UUID id, UUID projectId, String workspace, Instant grantRevision,
                            State state, Long processId, Instant processStartedAt,
                            Instant createdAt, Instant updatedAt, Disposition disposition) {
    public enum State { RESERVED, ACTIVE, RECOVERY_REQUIRED, RELEASED }
    public enum Disposition { NOT_STARTED, OBSERVED_STOPPED, OPERATOR_RECONCILED }
    public TerminalLease {
        Objects.requireNonNull(id); Objects.requireNonNull(projectId);
        Objects.requireNonNull(workspace); Objects.requireNonNull(grantRevision);
        Objects.requireNonNull(state); Objects.requireNonNull(createdAt); Objects.requireNonNull(updatedAt);
        Path path = Path.of(workspace);
        if (!path.isAbsolute() || !path.normalize().equals(path) || path.getParent() == null)
            throw new IllegalArgumentException("Terminal workspace must be canonical and non-root");
        if ((processId == null) != (processStartedAt == null) || (processId != null && processId <= 0)
                || (state == State.ACTIVE && processId == null)
                || (state == State.RESERVED && processId != null)
                || (state == State.RELEASED) != (disposition != null))
            throw new IllegalArgumentException("Invalid terminal ownership state");
    }
    public boolean ownsWorkspace() { return state != State.RELEASED; }
}
