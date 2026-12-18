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

    /**
     * Atomically settles an intent with its verified terminal outcome and stopped-resource receipt.
     * All preceding tool/usage evidence must already have been delivered. Unlike a resumable
     * completion this may settle a cancellation, but it must never expose an intermediate safe
     * checkpoint or release ownership before the terminal event commits. Unknown outcomes are not receipts.
     */
    default void finish(String operationId, RuntimeCheckpoint checkpoint, EventPayload.RunFinished result) {
        throw new RuntimeCleanupException("The journal cannot atomically commit a terminal operation receipt");
    }

    /** Direct in-process callers have no durable recovery promise. */
    RuntimeJournal TRANSIENT = new RuntimeJournal() {
        @Override public void save(RuntimeCheckpoint checkpoint) { }
        @Override public void begin(String operationId, String kind, String description) { }
        @Override public void complete(String operationId, RuntimeCheckpoint checkpoint) { }
        @Override public void finish(String operationId, RuntimeCheckpoint checkpoint, EventPayload.RunFinished result) { }
    };
}
