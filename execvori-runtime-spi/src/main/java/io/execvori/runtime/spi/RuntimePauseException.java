package io.execvori.runtime.spi;

/** Control requested a cooperative pause after a durable safe checkpoint. */
public final class RuntimePauseException extends RuntimeException {
    public RuntimePauseException(String message) { super(message); }
}
