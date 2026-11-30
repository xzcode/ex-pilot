package io.execvori.control.store;

public final class StoreConflictException extends StoreException {
    public StoreConflictException(String message) { super(message); }
    public StoreConflictException(String message, Throwable cause) { super(message, cause); }
}
