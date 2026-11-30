package io.execvori.control;

/** A safe, actionable worktree lifecycle conflict; messages contain no subprocess diagnostics. */
public final class WorktreeConflictException extends RuntimeException {
    public WorktreeConflictException(String message) { super(message); }
}
