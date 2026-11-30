package io.execvori.domain;

/** States shared by runtimes; a completed attempt cannot be reopened. */
public enum RunState {
    QUEUED, RUNNING, WAITING_APPROVAL, PAUSED, RECOVERING, SUCCEEDED, FAILED, CANCELED;

    public boolean isTerminal() {
        return this == SUCCEEDED || this == FAILED || this == CANCELED;
    }

    public boolean canTransitionTo(RunState next) {
        if (next == null || next == this || isTerminal()) {
            return false;
        }
        return switch (this) {
            case QUEUED -> next == RUNNING || next == FAILED || next == CANCELED;
            case RUNNING -> next == WAITING_APPROVAL || next == PAUSED || next == RECOVERING
                    || next.isTerminal();
            case WAITING_APPROVAL -> next == RUNNING || next == PAUSED || next == FAILED || next == CANCELED;
            case PAUSED -> next == RUNNING || next == RECOVERING || next == FAILED || next == CANCELED;
            case RECOVERING -> next == RUNNING || next == PAUSED || next == FAILED || next == CANCELED;
            case SUCCEEDED, FAILED, CANCELED -> false;
        };
    }
}
