package io.execvori.runtime.external;

/** A bounded, non-secret diagnostic suitable for the durable event log. */
final class ProviderException extends RuntimeException {
    ProviderException(String message) { super(message); }
}
