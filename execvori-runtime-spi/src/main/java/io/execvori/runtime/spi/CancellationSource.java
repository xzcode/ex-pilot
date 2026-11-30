package io.execvori.runtime.spi;

import java.util.concurrent.atomic.AtomicBoolean;

/** A thread-safe, one-way cancellation signal, independently owned by the caller. */
public final class CancellationSource implements CancellationToken {
    private final AtomicBoolean canceled = new AtomicBoolean();

    public void cancel() {
        canceled.set(true);
    }

    @Override
    public boolean isCancellationRequested() {
        return canceled.get();
    }
}
