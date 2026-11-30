package io.execvori.runtime.stub;

import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.runtime.spi.AgentRuntime;
import io.execvori.runtime.spi.CancellationSource;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RunRequest;
import io.execvori.runtime.spi.RuntimeCapability;
import io.execvori.runtime.spi.RuntimeDescriptor;
import io.execvori.runtime.spi.RuntimeEvent;
import io.execvori.runtime.spi.RuntimeSession;
import io.execvori.runtime.spi.SessionRequest;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * In-memory M0 fixture. It never invokes models, tools, network, files or subprocesses.
 * Output behavior is deterministic; IDs and timestamps identify each independent execution.
 */
public final class StubRuntime implements AgentRuntime {
    public static final RuntimeDescriptor DESCRIPTOR = new RuntimeDescriptor(
            "stub", "M0 demonstration runtime", "0.1.0",
            Set.of(RuntimeCapability.STREAMING_TEXT, RuntimeCapability.CANCELLATION));

    private final Clock clock;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Set<StubSession> sessions = ConcurrentHashMap.newKeySet();

    public StubRuntime() {
        this(Clock.systemUTC());
    }

    public StubRuntime(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public RuntimeDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public RuntimeSession openSession(SessionRequest request) {
        Objects.requireNonNull(request, "request");
        if (closed.get()) {
            throw new IllegalStateException("Runtime is closed");
        }
        StubSession session = new StubSession(new Session(UUID.randomUUID(), request.project().id(),
                descriptor().id(), clock.instant()));
        sessions.add(session);
        // Closing concurrently with opening cannot leave an unowned session alive.
        if (closed.get()) {
            session.close();
            throw new IllegalStateException("Runtime is closed");
        }
        return session;
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            sessions.forEach(StubSession::close);
            sessions.clear();
        }
    }

    private final class StubSession implements RuntimeSession {
        private final Session metadata;
        private final AtomicBoolean sessionClosed = new AtomicBoolean();
        private final AtomicReference<Execution> active = new AtomicReference<>();

        private StubSession(Session metadata) {
            this.metadata = metadata;
        }

        @Override
        public Session session() {
            return metadata;
        }

        @Override
        public Run execute(RunRequest request, Consumer<RuntimeEvent> observer, CancellationToken cancellation) {
            Objects.requireNonNull(request, "request");
            Objects.requireNonNull(observer, "observer");
            Objects.requireNonNull(cancellation, "cancellation");
            if (sessionClosed.get()) {
                throw new IllegalStateException("Session is closed");
            }
            Execution execution = new Execution(request, observer, cancellation);
            if (!active.compareAndSet(null, execution)) {
                throw new IllegalStateException("A session permits only one active run");
            }
            try {
                return execution.execute();
            } finally {
                active.compareAndSet(execution, null);
            }
        }

        @Override
        public void cancel() {
            Execution execution = active.get();
            if (execution != null) {
                execution.localCancellation.cancel();
            }
        }

        @Override
        public void close() {
            sessionClosed.set(true);
            cancel();
            sessions.remove(this);
        }

        private final class Execution {
            private final Consumer<RuntimeEvent> observer;
            private final CancellationToken callerCancellation;
            private final CancellationSource localCancellation = new CancellationSource();
            private Run run;
            private long sequence;
            private Instant lastTimestamp;

            private Execution(RunRequest request, Consumer<RuntimeEvent> observer,
                              CancellationToken callerCancellation) {
                this.observer = observer;
                this.callerCancellation = callerCancellation;
                this.run = Run.queued(request.runId(), metadata.id(), clock.instant());
                this.lastTimestamp = run.createdAt();
            }

            private Run execute() {
                if (isCanceled()) {
                    return finish(RunState.CANCELED, "Demo canceled before execution.");
                }
                run = run.transitionTo(RunState.RUNNING, nextTimestamp());
                emit(EventType.STATE_CHANGED, new EventPayload.StateChanged(RunState.QUEUED, RunState.RUNNING));
                if (isCanceled()) {
                    return finish(RunState.CANCELED, "Demo canceled. No model or tools were invoked.");
                }
                emit(EventType.TEXT_DELTA, new EventPayload.TextDelta(
                        "Execvori EX M0 demo: request accepted. This is a deterministic stub; "
                                + "no model or tools were invoked."));
                if (isCanceled()) {
                    return finish(RunState.CANCELED, "Demo canceled. No model or tools were invoked.");
                }
                return finish(RunState.SUCCEEDED,
                        "M0 demonstration completed in memory. No task was executed by an AI model.");
            }

            private boolean isCanceled() {
                return sessionClosed.get() || localCancellation.isCancellationRequested()
                        || callerCancellation.isCancellationRequested() || Thread.currentThread().isInterrupted();
            }

            private Run finish(RunState terminal, String summary) {
                run = run.transitionTo(terminal, nextTimestamp());
                emit(EventType.RUN_FINISHED, new EventPayload.RunFinished(terminal, summary));
                return run;
            }

            private void emit(EventType type, EventPayload payload) {
                observer.accept(new RuntimeEvent(UUID.randomUUID(), run.id(), ++sequence, nextTimestamp(),
                        descriptor().id(), 1, type, payload));
            }

            private Instant nextTimestamp() {
                Instant now = clock.instant();
                if (now.isAfter(lastTimestamp)) {
                    lastTimestamp = now;
                }
                return lastTimestamp;
            }
        }
    }
}
