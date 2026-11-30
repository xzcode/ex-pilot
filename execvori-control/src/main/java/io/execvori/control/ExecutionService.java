package io.execvori.control;

import io.execvori.control.store.EventPage;
import io.execvori.control.store.ExecutionStore;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreNotFoundException;
import io.execvori.domain.Approval;
import io.execvori.domain.ApprovalStatus;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.Project;
import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.runtime.spi.CancellationSource;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RunRequest;
import io.execvori.runtime.spi.RuntimeDescriptor;
import io.execvori.runtime.spi.RuntimeEvent;
import io.execvori.runtime.spi.RuntimeSession;
import io.execvori.runtime.spi.SessionRequest;
import io.execvori.runtime.stub.StubRuntime;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Local durable control plane. All execution scenarios are explicit demonstration fixtures. */
public final class ExecutionService implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(ExecutionService.class.getName());
    private static final Set<String> SCENARIOS = Set.of("normal", "approval", "wait");
    private static final int MAX_PROMPT_CHARS = 16_384;
    private final ExecutionStore store;
    private final ScheduledExecutorService dispatcher;
    private final ThreadPoolExecutor workers;
    private final Semaphore slots;
    private final Object dispatchGate = new Object();
    private final ConcurrentMap<UUID, CancellationSource> active = new ConcurrentHashMap<>();
    private final ConcurrentMap<UUID, UUID> activeSessions = new ConcurrentHashMap<>();
    private final AtomicBoolean closing = new AtomicBoolean();
    private final AtomicBoolean dispatchFailureReported = new AtomicBoolean();

    public ExecutionService(ExecutionStore store, int maxConcurrency) {
        this.store = Objects.requireNonNull(store, "store");
        if (maxConcurrency < 1 || maxConcurrency > 256) {
            throw new IllegalArgumentException("maxConcurrency must be between 1 and 256");
        }
        // Started work has an uncertain outcome after process loss; only queued work is auto-dispatched.
        store.recoverInterrupted(Instant.now());
        slots = new Semaphore(maxConcurrency);
        workers = new ThreadPoolExecutor(maxConcurrency, maxConcurrency, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(maxConcurrency), namedThreads("execvori-worker"));
        dispatcher = Executors.newSingleThreadScheduledExecutor(namedThreads("execvori-dispatch"));
        dispatcher.scheduleWithFixedDelay(this::dispatchSafely, 10, 100, TimeUnit.MILLISECONDS);
    }

    public List<RuntimeDescriptor> runtimes() {
        return List.of(StubRuntime.DESCRIPTOR);
    }

    public Project createProject(String name, String workspace) {
        ensureOpen();
        if (workspace == null || workspace.isBlank()) {
            throw new IllegalArgumentException("workspace must be an absolute path");
        }
        // Metadata only. This path does not grant permission to read or execute project files.
        return store.createProject(new Project(UUID.randomUUID(), name, Path.of(workspace), Instant.now()));
    }

    public List<Project> projects(int limit, long offset) {
        ensureOpen();
        return store.listProjects(limit, offset);
    }

    public Project project(UUID id) {
        ensureOpen();
        return store.findProject(id).orElseThrow(() -> new StoreNotFoundException("Project not found"));
    }

    public Session createSession(UUID projectId, String runtimeId) {
        ensureOpen();
        project(projectId);
        String selected = runtimeId == null ? "stub" : runtimeId;
        if (!"stub".equals(selected)) {
            throw new IllegalArgumentException("Only the stub runtime is available in M1");
        }
        return store.createSession(new Session(UUID.randomUUID(), projectId, selected, Instant.now()));
    }

    public List<Session> sessions(UUID projectId, int limit, long offset) {
        project(projectId);
        return store.listSessions(projectId, limit, offset);
    }

    public Session session(UUID id) {
        ensureOpen();
        return store.findSession(id).orElseThrow(() -> new StoreNotFoundException("Session not found"));
    }

    public ManagedRun startRun(UUID sessionId, String prompt, String scenario) {
        ensureOpen();
        session(sessionId);
        return newAttempt(sessionId, prompt, scenario == null ? "normal" : scenario, null);
    }

    public ManagedRun run(UUID id) {
        ensureOpen();
        return requiredRun(id);
    }

    public List<ManagedRun> runs(UUID sessionId, int limit, long offset) {
        ensureOpen();
        if (sessionId != null) {
            session(sessionId);
        }
        return store.listRuns(sessionId, limit, offset);
    }

    public ManagedRun cancel(UUID id) {
        ensureOpen();
        ManagedRun canceled = store.cancelRun(id, Instant.now());
        CancellationSource token = active.get(id);
        if (token != null) {
            token.cancel();
        }
        return canceled;
    }

    public ManagedRun retry(UUID id) {
        ManagedRun previous = run(id);
        if (!previous.run().state().isTerminal() && previous.run().state() != RunState.PAUSED) {
            throw new StoreConflictException("Only a terminal or paused attempt can be retried");
        }
        return newAttempt(previous.run().sessionId(), previous.prompt(), previous.scenario(), id);
    }

    public List<Approval> approvals(UUID runId) {
        run(runId);
        return store.listApprovals(runId);
    }

    public Approval decide(UUID approvalId, boolean approved) {
        ensureOpen();
        return store.decideApproval(approvalId, approved, Instant.now());
    }

    public EventPage events(UUID runId, long after, int limit) {
        ensureOpen();
        return store.readEvents(runId, after, limit);
    }

    private ManagedRun newAttempt(UUID sessionId, String prompt, String scenario, UUID previousRunId) {
        if (prompt == null || prompt.isBlank() || prompt.length() > MAX_PROMPT_CHARS) {
            throw new IllegalArgumentException("prompt must contain 1 to 16384 UTF-16 code units and not be blank");
        }
        if (!SCENARIOS.contains(scenario)) {
            throw new IllegalArgumentException("scenario must be normal, approval or wait");
        }
        Run run = Run.queued(UUID.randomUUID(), sessionId, Instant.now());
        return store.createRun(new ManagedRun(run, prompt, scenario, previousRunId));
    }

    private void dispatchSafely() {
        if (closing.get() || slots.availablePermits() == 0) {
            return;
        }
        try {
            for (ManagedRun candidate : store.queuedRuns(slots.availablePermits())) {
                // Closing and claim/submission cannot cross: once shutdown starts, no queued
                // attempt can be claimed after the shutdown recovery pass.
                synchronized (dispatchGate) {
                    if (closing.get() || !slots.tryAcquire()) {
                        break;
                    }
                    UUID id = candidate.run().id();
                    UUID sessionId = candidate.run().sessionId();
                    if (activeSessions.putIfAbsent(sessionId, id) != null) {
                        slots.release();
                        continue;
                    }
                    CancellationSource cancellation = new CancellationSource();
                    boolean submitted = false;
                    active.put(id, cancellation);
                    try {
                        store.append(id, UUID.randomUUID(), "control", EventType.STATE_CHANGED,
                                new EventPayload.StateChanged(RunState.QUEUED, RunState.RUNNING),
                                RunState.QUEUED, RunState.RUNNING, Instant.now());
                        workers.execute(() -> executeAttempt(candidate, cancellation));
                        submitted = true;
                    } catch (StoreConflictException ignored) {
                        // A queued task may be canceled between discovery and the atomic claim.
                    } finally {
                        if (!submitted) {
                            active.remove(id, cancellation);
                            activeSessions.remove(sessionId, id);
                            slots.release();
                        }
                    }
                }
            }
            dispatchFailureReported.set(false);
        } catch (RuntimeException error) {
            if (!closing.get() && dispatchFailureReported.compareAndSet(false, true)) {
                LOG.log(System.Logger.Level.ERROR, "Persisted run dispatch failed; queued work is retained", error);
            }
        }
    }

    private void executeAttempt(ManagedRun attempt, CancellationSource cancellation) {
        UUID id = attempt.run().id();
        try {
            if (stopped(cancellation) || requiredRun(id).run().state().isTerminal()) {
                return;
            }
            if ("approval".equals(attempt.scenario()) && !approvalGate(id, cancellation)) {
                return;
            }
            if ("wait".equals(attempt.scenario())) {
                appendText(id, "M1 wait fixture is running until canceled. No model or tools are invoked.");
                while (!stopped(cancellation)) {
                    Thread.sleep(50);
                }
                return;
            }
            Session metadata = store.findSession(attempt.run().sessionId()).orElseThrow();
            Project project = store.findProject(metadata.projectId()).orElseThrow();
            try (StubRuntime runtime = new StubRuntime();
                 RuntimeSession runtimeSession = runtime.openSession(new SessionRequest(project))) {
                runtimeSession.execute(new RunRequest(id, attempt.prompt()),
                        event -> acceptRuntimeEvent(id, event), cancellation);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            if (!closing.get()) {
                cancelAfterInterruption(id);
            }
        } catch (StoreConflictException race) {
            if (!closing.get()) {
                ManagedRun current = requiredRun(id);
                if (!current.run().state().isTerminal() && current.run().state() != RunState.PAUSED) {
                    failAttempt(id, race);
                }
            }
        } catch (RuntimeException error) {
            if (!closing.get()) {
                failAttempt(id, error);
            }
        } finally {
            active.remove(id, cancellation);
            activeSessions.remove(attempt.run().sessionId(), id);
            slots.release();
        }
    }

    private boolean approvalGate(UUID id, CancellationSource cancellation) throws InterruptedException {
        Approval requested = store.requestApproval(id, UUID.randomUUID(),
                "Allow the demonstration runtime to continue? This grants no tool or filesystem access.", Instant.now());
        while (!stopped(cancellation)) {
            Approval approval = store.findApproval(requested.id()).orElseThrow();
            if (approval.status() == ApprovalStatus.APPROVED) {
                store.append(id, UUID.randomUUID(), "control", EventType.STATE_CHANGED,
                        new EventPayload.StateChanged(RunState.WAITING_APPROVAL, RunState.RUNNING),
                        RunState.WAITING_APPROVAL, RunState.RUNNING, Instant.now());
                return true;
            }
            if (approval.status() == ApprovalStatus.DENIED) {
                store.append(id, UUID.randomUUID(), "control", EventType.RUN_FINISHED,
                        new EventPayload.RunFinished(RunState.FAILED, "The demonstration approval was denied."),
                        RunState.WAITING_APPROVAL, RunState.FAILED, Instant.now());
                return false;
            }
            if (approval.status() == ApprovalStatus.EXPIRED) {
                return false;
            }
            Thread.sleep(50);
        }
        return false;
    }

    private void acceptRuntimeEvent(UUID id, RuntimeEvent event) {
        if (closing.get() || requiredRun(id).run().state().isTerminal()) {
            return;
        }
        if (event.type() == EventType.STATE_CHANGED) {
            // The durable queue claim already recorded QUEUED -> RUNNING before dispatch.
            return;
        }
        RunState next = event.payload() instanceof EventPayload.RunFinished finished
                ? finished.state() : RunState.RUNNING;
        store.append(id, event.eventId(), event.source(), event.type(), event.payload(),
                RunState.RUNNING, next, event.timestamp());
    }

    private void appendText(UUID id, String text) {
        store.append(id, UUID.randomUUID(), "stub", EventType.TEXT_DELTA, new EventPayload.TextDelta(text),
                RunState.RUNNING, RunState.RUNNING, Instant.now());
    }

    private void cancelAfterInterruption(UUID id) {
        try {
            if (!requiredRun(id).run().state().isTerminal()) {
                store.cancelRun(id, Instant.now());
            }
        } catch (RuntimeException error) {
            LOG.log(System.Logger.Level.ERROR, "Unable to record interrupted fixture cancellation", error);
        }
    }

    private void failAttempt(UUID id, RuntimeException error) {
        LOG.log(System.Logger.Level.ERROR, "Demonstration execution failed for run " + id, error);
        try {
            ManagedRun current = requiredRun(id);
            if (!current.run().state().isTerminal() && current.run().state() != RunState.PAUSED) {
                store.append(id, UUID.randomUUID(), "control", EventType.RUN_FINISHED,
                        new EventPayload.RunFinished(RunState.FAILED, "Demonstration execution failed. See local diagnostics."),
                        current.run().state(), RunState.FAILED, Instant.now());
            }
        } catch (RuntimeException persistenceError) {
            LOG.log(System.Logger.Level.ERROR, "Unable to persist run failure; recovery will reconcile it", persistenceError);
        }
    }

    private ManagedRun requiredRun(UUID id) {
        return store.findRun(id).orElseThrow(() -> new StoreNotFoundException("Run not found"));
    }

    private boolean stopped(CancellationSource cancellation) {
        return closing.get() || cancellation.isCancellationRequested() || Thread.currentThread().isInterrupted();
    }

    private void ensureOpen() {
        if (closing.get()) {
            throw new StoreConflictException("The local controller is shutting down");
        }
    }

    private static ThreadFactory namedThreads(String prefix) {
        AtomicInteger count = new AtomicInteger();
        return work -> {
            Thread thread = new Thread(work, prefix + "-" + count.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    /** Stops owned threads before the independently owned store is closed. */
    @Override
    public synchronized void close() {
        synchronized (dispatchGate) {
            if (!closing.compareAndSet(false, true)) {
                return;
            }
            dispatcher.shutdownNow();
            active.values().forEach(CancellationSource::cancel);
            workers.shutdownNow();
        }
        // Preserve caller cancellation, but do not let an already-interrupted caller skip
        // joining owned threads and close their independently owned database underneath them.
        boolean interrupted = Thread.interrupted();
        try {
            for (ExecutorService executor : List.of(dispatcher, workers)) {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (!executor.isTerminated()) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) {
                        LOG.log(System.Logger.Level.WARNING,
                                "Controller executor did not stop within the shutdown deadline: "
                                        + (executor == dispatcher ? "dispatcher" : "workers"));
                        break;
                    }
                    try {
                        executor.awaitTermination(remaining, TimeUnit.NANOSECONDS);
                    } catch (InterruptedException error) {
                        interrupted = true;
                    }
                }
            }
            store.recoverInterrupted(Instant.now());
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
