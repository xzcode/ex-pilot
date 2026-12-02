package io.execvori.runtime.nativeapi;

/** Sanitized transport failure. Provider bodies, credentials and raw transport causes are omitted. */
public final class NativeModelException extends RuntimeException {
    public NativeModelException(String message) { super(message); }
}
