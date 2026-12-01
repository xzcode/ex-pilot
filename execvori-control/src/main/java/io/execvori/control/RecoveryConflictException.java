package io.execvori.control;

/** A recovery refusal whose bounded message is safe to show in the local control API. */
public final class RecoveryConflictException extends RuntimeException {
    public RecoveryConflictException(String message) { super(message); }
}
