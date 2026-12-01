package io.execvori.runtime.spi;

/**
 * Synchronous durable boundary. A successful begin must precede the external operation;
 * complete atomically records its known outcome and the next safe checkpoint. Exceptions
 * must abort execution. An unresolved begin is never permission to replay an operation.
 */
public interface RuntimeJournal {
    void save(RuntimeCheckpoint checkpoint);
    void begin(String operationId, String kind, String description);
    void complete(String operationId, RuntimeCheckpoint checkpoint);

    /** Direct in-process callers have no durable recovery promise. */
    RuntimeJournal TRANSIENT = new RuntimeJournal() {
        @Override public void save(RuntimeCheckpoint checkpoint) { }
        @Override public void begin(String operationId, String kind, String description) { }
        @Override public void complete(String operationId, RuntimeCheckpoint checkpoint) { }
    };
}
