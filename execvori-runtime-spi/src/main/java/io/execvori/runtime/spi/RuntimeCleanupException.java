package io.execvori.runtime.spi;

/** The runtime cannot confirm that its owned processes stopped; no terminal result is safe. */
public final class RuntimeCleanupException extends RuntimeException {
    public RuntimeCleanupException(String message) { super(message); }
}
