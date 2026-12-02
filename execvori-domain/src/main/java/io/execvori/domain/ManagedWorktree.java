package io.execvori.domain;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Durable ownership intent for a linked checkout. Project/session history survives removal. */
public record ManagedWorktree(UUID id, UUID parentProjectId, UUID projectId, UUID sessionId,
                              String workspace, String branch, String baseCommit, String commonDirectory,
                              State state, String problem, Instant createdAt, Instant updatedAt) {
    public enum State {
        CREATING, READY, REMOVING, REMOVED, RECOVERY_REQUIRED;

        public boolean canTransitionTo(State next) {
            return switch (this) {
                case CREATING -> next == READY || next == RECOVERY_REQUIRED;
                case READY -> next == REMOVING;
                case REMOVING -> next == REMOVED || next == RECOVERY_REQUIRED;
                case RECOVERY_REQUIRED -> next == READY || next == REMOVED;
                case REMOVED -> false;
            };
        }
    }

    public ManagedWorktree {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(parentProjectId, "parentProjectId");
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(branch, "branch");
        Objects.requireNonNull(baseCommit, "baseCommit");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (!Path.of(workspace).isAbsolute() || !Path.of(commonDirectory).isAbsolute()) {
            throw new IllegalArgumentException("Managed worktree paths must be absolute");
        }
        if (parentProjectId.equals(projectId)) throw new IllegalArgumentException("A worktree requires its own project");
    }

    public ManagedWorktree transition(State next, String detail, Instant now) {
        return new ManagedWorktree(id, parentProjectId, projectId, sessionId, workspace, branch,
                baseCommit, commonDirectory, next, detail, createdAt, now);
    }
}
