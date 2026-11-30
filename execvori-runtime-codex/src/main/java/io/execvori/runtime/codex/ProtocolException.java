package io.execvori.runtime.codex;

/** Messages are deliberately adapter-authored; raw config, provider stderr and credentials are never logged. */
final class ProtocolException extends RuntimeException {
    ProtocolException(String message) { super(message); }
}
