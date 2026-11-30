package io.execvori.control;

/** A registered path does not authorize workspace execution. */
public final class WorkspaceAuthorizationException extends RuntimeException {
    public WorkspaceAuthorizationException(String message) { super(message); }
}
