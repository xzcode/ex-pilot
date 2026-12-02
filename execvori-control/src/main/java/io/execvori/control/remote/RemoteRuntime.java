package io.execvori.control.remote;

import static io.execvori.control.remote.RemoteProtocol.*;
import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.runtime.spi.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Local SPI adapter for a durable, authenticated remote lease. It never guesses remote cleanup. */
public final class RemoteRuntime implements AgentRuntime {
    private static final RuntimeDescriptor DESCRIPTOR = new RuntimeDescriptor("remote", "Remote worker", "0.8.0",
            Set.of(RuntimeCapability.STREAMING_TEXT, RuntimeCapability.CANCELLATION, RuntimeCapability.APPROVALS,
                    RuntimeCapability.TOOL_EVENTS, RuntimeCapability.WORKSPACE_EXECUTION, RuntimeCapability.REMOTE_EXECUTION));
    private final RemoteCoordinator coordinator;
    private final boolean enabled;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Set<RemoteSession> sessions = ConcurrentHashMap.newKeySet();
    public RemoteRuntime(RemoteCoordinator coordinator) { this(coordinator, true); }
    public RemoteRuntime(RemoteCoordinator coordinator, boolean enabled) { this.coordinator = Objects.requireNonNull(coordinator); this.enabled = enabled; }
    @Override public RuntimeDescriptor descriptor() { return DESCRIPTOR; }
    @Override public RuntimeAvailability availability() {
        return new RuntimeAvailability("remote", enabled && !closed.get(), "0.8.0", !enabled ? "Remote execution is disabled; retained leases can still be reconciled"
                : closed.get() ? "Remote runtime is closed" : "Remote worker enabled; each project requires an explicit binding and a connected worker");
    }
    @Override public RuntimeSession openSession(SessionRequest request) {
        if (!enabled || closed.get()) throw new IllegalStateException("Remote runtime is disabled or closed");
        if (coordinator.binding(request.project().id()) == null) throw new RuntimeCleanupException("The project has no explicit remote workspace binding");
        var session = new RemoteSession(new Session(UUID.randomUUID(), request.project().id(), "remote", Instant.now()));
        sessions.add(session);
        if (closed.get()) { session.close(); throw new RuntimeCleanupException("Remote runtime is closing"); }
        return session;
    }
    public void reconcileRun(UUID runId, boolean confirmedStopped) { coordinator.reconcileRun(runId, confirmedStopped); }
    @Override public void close() { if (closed.compareAndSet(false, true)) sessions.forEach(RemoteSession::close); }
    private final class RemoteSession implements RuntimeSession {
        private final Session metadata;
        private final AtomicBoolean canceled = new AtomicBoolean();
        private final AtomicBoolean sessionClosed = new AtomicBoolean();
        private final AtomicBoolean executing = new AtomicBoolean();
        RemoteSession(Session metadata) { this.metadata = metadata; }
        @Override public Session session() { return metadata; }
        @Override public Run execute(RunRequest request, Consumer<RuntimeEvent> observer, CancellationToken cancellation) {
            return execute(request, observer, cancellation, (approval, token) -> false);
        }
        @Override public Run execute(RunRequest request, Consumer<RuntimeEvent> observer, CancellationToken cancellation, ApprovalHandler approvals) {
            if (!executing.compareAndSet(false, true)) throw new RuntimeCleanupException("A remote session already owns execution");
            Lease lease = null; Instant started = Instant.now(); long after = 0;
            try {
                while (lease == null) {
                    if (stopped(cancellation)) return finish(request, observer, null, 1, RunState.CANCELED, "Canceled before remote delivery", started);
                    lease = coordinator.offer(request.runId(), metadata.projectId(), request.prompt());
                    if (lease == null) Thread.sleep(50);
                }
                while (true) {
                    if (Thread.currentThread().isInterrupted() || closed.get()) throw new RuntimeCleanupException("The local controller stopped supervising the remote lease");
                    if (stopped(cancellation) || coordinator.cancellationRequested(request.runId())) coordinator.cancel(lease.id());
                    lease = coordinator.lease(lease.id());
                    if (lease.state() == LeaseState.UNCERTAIN || lease.state() == LeaseState.RECONCILED)
                        throw new RuntimeCleanupException("Remote execution or cleanup is uncertain; review and reconcile the worker workspace");
                    if (!coordinator.runActive(request.runId())) throw new RuntimeCleanupException("Local run ownership changed while the remote lease was active");
                    for (StoredFrame stored : coordinator.frames(lease.id(), after)) {
                        Frame frame = stored.frame();
                        if (frame.sequence() != after + 1) throw new RuntimeCleanupException("The durable remote frame sequence has a gap");
                        switch (frame.kind()) {
                            case EVENT -> observer.accept(new RuntimeEvent(eventId(lease.id(), frame.sequence()), request.runId(),
                                    frame.sequence(), stored.receivedAt(), "remote", 1, frame.eventType(), frame.payload()));
                            case APPROVAL -> {
                                UUID leaseId = lease.id();
                                var remoteRequest = frame.approval();
                                var scoped = new RuntimeApproval(leaseId + ":" + remoteRequest.providerRequestId(), remoteRequest.operation(), remoteRequest.description());
                                boolean approved = approvals.approve(scoped, () -> stopped(cancellation)
                                        || coordinator.lease(leaseId).state() != LeaseState.ACTIVE);
                                coordinator.decision(leaseId, new Decision(frame.sequence(), remoteRequest.providerRequestId(), approved));
                            }
                            case UNCERTAIN -> throw new RuntimeCleanupException("Worker reported uncertain operation or process cleanup");
                            case FINISHED -> {
                                Lease current = coordinator.lease(lease.id());
                                if (!frame.cleanupConfirmed() || current.state() != LeaseState.FINISHED
                                        || coordinator.worker(current.workerId()).revokedAt() != null)
                                    throw new RuntimeCleanupException("Remote completion has no confirmed cleanup");
                                RunState result = current.cancelRequested() || stopped(cancellation)
                                        || coordinator.cancellationRequested(request.runId()) ? RunState.CANCELED : frame.result();
                                Run completed = finish(request, observer, lease.id(), frame.sequence(), result, frame.summary(), started);
                                coordinator.processed(lease.id(), frame.sequence());
                                return completed;
                            }
                        }
                        coordinator.processed(lease.id(), frame.sequence()); after = frame.sequence();
                    }
                    Thread.sleep(25);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                if (lease != null) markUncertain(lease.id());
                throw new RuntimeCleanupException("Remote supervision was interrupted; cleanup is unconfirmed");
            } catch (RuntimeException failure) {
                if (lease != null) markUncertain(lease.id());
                if (failure instanceof RuntimeCleanupException uncertainty) throw uncertainty;
                throw new RuntimeCleanupException("Remote supervision could not confirm durable execution and cleanup");
            } finally { executing.set(false); }
        }
        private void markUncertain(UUID leaseId) {
            try { coordinator.uncertain(leaseId, "Controller could not confirm completion and cleanup"); }
            catch (RuntimeException ignored) { /* The local PAUSED guard remains the final ownership boundary. */ }
        }
        private Run finish(RunRequest request, Consumer<RuntimeEvent> observer, UUID leaseId, long sequence,
                           RunState result, String summary, Instant started) {
            Instant now = Instant.now();
            UUID id = leaseId == null ? UUID.nameUUIDFromBytes((request.runId() + ":remote-undelivered").getBytes(StandardCharsets.UTF_8))
                    : eventId(leaseId, sequence);
            observer.accept(new RuntimeEvent(id, request.runId(), sequence, now, "remote", 1, EventType.RUN_FINISHED,
                    new EventPayload.RunFinished(result, summary)));
            return new Run(request.runId(), metadata.id(), result, started, now);
        }
        private boolean stopped(CancellationToken token) { return canceled.get() || sessionClosed.get() || token.isCancellationRequested() || Thread.currentThread().isInterrupted(); }
        @Override public void cancel() { canceled.set(true); }
        @Override public void close() { sessionClosed.set(true); cancel(); sessions.remove(this); }
    }
    private static UUID eventId(UUID leaseId, long sequence) {
        return UUID.nameUUIDFromBytes(("remote:" + leaseId + ":" + sequence).getBytes(StandardCharsets.UTF_8));
    }
}
