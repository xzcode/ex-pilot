package io.execvori.control.store;

import io.execvori.domain.WorkspaceAuthorization;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Terminal intent and closure receipts. No command, environment, or terminal bytes are stored. */
public interface TerminalStore {
    TerminalLease reserveTerminal(UUID id, WorkspaceAuthorization expected, Instant now);
    TerminalLease activateTerminal(UUID id, long pid, Instant processStartedAt, Instant now);
    TerminalLease requireTerminalRecovery(UUID id, Instant now);
    TerminalLease releaseTerminal(UUID id, TerminalLease.State expected, TerminalLease.Disposition disposition, Instant now);
    Optional<TerminalLease> findTerminal(UUID id);
    List<TerminalLease> listTerminals(UUID projectId, int limit, long offset);
}
