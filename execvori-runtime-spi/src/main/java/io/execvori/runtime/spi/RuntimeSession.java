package io.execvori.runtime.spi;

import io.execvori.domain.Run;
import io.execvori.domain.Session;
import java.util.function.Consumer;

/**
 * One active execution per session. Callers must offload synchronous execution from HTTP event loops.
 * Observer callbacks run in order on the execution thread and provide backpressure. A callback failure
 * aborts execution and propagates to the caller; adapters must not report success after that failure.
 */
public interface RuntimeSession extends AutoCloseable {
    Session session();

    Run execute(RunRequest request, Consumer<RuntimeEvent> observer, CancellationToken cancellation);

    default Run execute(RunRequest request, Consumer<RuntimeEvent> observer, CancellationToken cancellation,
                        ApprovalHandler approvals) {
        return execute(request, observer, cancellation);
    }

    /** An unsupported runtime must never silently drop structured input. */
    default Run executeWithImages(RunRequest request, java.util.List<RunImage> images,
                                  Consumer<RuntimeEvent> observer, CancellationToken cancellation, ApprovalHandler approvals) {
        throw new UnsupportedCapabilityException(session().runtimeId(), RuntimeCapability.IMAGE_INPUT);
    }

    /** A journal-capable image runtime must preserve its normal operation and checkpoint boundaries. */
    default Run executeWithImages(RunRequest request, java.util.List<RunImage> images,
                                  Consumer<RuntimeEvent> observer, CancellationToken cancellation,
                                  ApprovalHandler approvals, RuntimeJournal journal) {
        throw new UnsupportedCapabilityException(session().runtimeId(), RuntimeCapability.IMAGE_INPUT);
    }

    /** Durable operation/checkpoint execution is explicit; it does not imply checkpoint continuation. */
    default Run execute(RunRequest request, Consumer<RuntimeEvent> observer, CancellationToken cancellation,
                        ApprovalHandler approvals, RuntimeJournal journal) {
        throw new UnsupportedCapabilityException(session().runtimeId(), RuntimeCapability.RESUME);
    }

    /** Requests cancellation of the current execution; an idle session is unaffected. */
    void cancel();

    /** Idempotently closes the session and requests cancellation of in-flight work. */
    @Override
    void close();
}
