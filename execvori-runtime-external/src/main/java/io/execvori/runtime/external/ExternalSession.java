package io.execvori.runtime.external;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.runtime.spi.*;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

abstract class ExternalSession implements RuntimeSession {
    final ExternalRuntime owner;
    final ExternalOptions options;
    final Path workspace;
    final WorkspaceBoundary boundary;
    private final Session metadata;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicReference<Execution> active = new AtomicReference<>();

    ExternalSession(ExternalRuntime owner, Path workspace, Session metadata) {
        this(owner, workspace, metadata, new WorkspaceBoundary(workspace));
    }
    ExternalSession(ExternalRuntime owner, Path workspace, Session metadata, WorkspaceBoundary boundary) {
        this.owner = owner; this.options = owner.options; this.workspace = workspace;
        this.metadata = metadata; this.boundary = boundary;
    }
    @Override public Session session() { return metadata; }
    @Override public Run execute(RunRequest request, Consumer<RuntimeEvent> observer, CancellationToken cancellation) {
        return execute(request, observer, cancellation, (approval, token) -> false);
    }
    @Override public Run execute(RunRequest request, Consumer<RuntimeEvent> observer, CancellationToken cancellation, ApprovalHandler approvals) {
        return executeWithImages(request, List.of(), observer, cancellation, approvals);
    }
    @Override public Run executeWithImages(RunRequest request, List<RunImage> images, Consumer<RuntimeEvent> observer,
                                          CancellationToken cancellation, ApprovalHandler approvals) {
        Objects.requireNonNull(request); Objects.requireNonNull(observer); Objects.requireNonNull(cancellation); Objects.requireNonNull(approvals);
        var reviewed = RunImage.reviewedList(images);
        if (!reviewed.isEmpty() && !owner.supportsImageInput())
            throw new UnsupportedCapabilityException(owner.id, RuntimeCapability.IMAGE_INPUT);
        if (closed.get()) throw new IllegalStateException("Provider session is closed");
        Execution execution = new Execution(request, reviewed, observer, cancellation, approvals);
        if (!active.compareAndSet(null, execution)) throw new IllegalStateException("A session permits one active execution");
        try { return execution.execute(); } finally { active.compareAndSet(execution, null); }
    }
    @Override public void cancel() { Execution execution = active.get(); if (execution != null) execution.localCancel.cancel(); }
    @Override public void close() {
        closed.set(true); Execution execution = active.get();
        if (execution != null) { execution.localCancel.cancel(); synchronized (execution.processGate) { if (execution.process != null) execution.process.stop(); } }
        owner.forget(this);
    }
    abstract RunState perform(Execution execution) throws IOException, InterruptedException;
    void afterStop() { }

    final class Execution {
        final RunRequest request;
        final List<RunImage> images;
        final ApprovalHandler approvals;
        private final Consumer<RuntimeEvent> observer;
        private final CancellationToken caller;
        private final CancellationSource localCancel = new CancellationSource();
        final Object processGate = new Object();
        JsonProcess process;
        private Run run;
        private Instant time = Instant.now();
        private long sequence;
        volatile long deadline;
        private final AtomicBoolean finished = new AtomicBoolean();
        private Thread watchdog;
        private int remaining = options.maxOutputChars();
        private boolean truncated;
        private boolean observerFailed;

        Execution(RunRequest request, List<RunImage> images, Consumer<RuntimeEvent> observer, CancellationToken caller, ApprovalHandler approvals) {
            this.request = request; this.images = images; this.observer = observer; this.caller = caller; this.approvals = approvals;
            run = Run.queued(request.runId(), metadata.id(), time);
            deadline = System.nanoTime() + options.startupTimeout().toNanos();
        }
        Run execute() {
            RunState outcome = RunState.FAILED;
            String summary = "Provider execution failed.";
            RuntimeException observedFailure = null;
            boolean interrupted = false;
            try {
                check();
                run = run.transitionTo(RunState.RUNNING, now());
                emit(EventType.STATE_CHANGED, new EventPayload.StateChanged(RunState.QUEUED, RunState.RUNNING));
                outcome = perform(this);
                summary = outcome == RunState.SUCCEEDED ? "Provider completed the matched task; owned process cleanup confirmed."
                        : outcome == RunState.CANCELED ? "Provider canceled the matched task; owned process cleanup confirmed."
                        : "Provider reported a failed task.";
            } catch (Canceled canceled) { outcome = RunState.CANCELED; summary = "Execution was canceled; owned process cleanup confirmed."; }
            catch (InterruptedException stop) { interrupted = true; outcome = RunState.CANCELED; summary = "Execution was interrupted; owned process cleanup confirmed."; }
            catch (ProviderException failure) {
                if (canceled()) { outcome = RunState.CANCELED; summary = "Execution was canceled; owned process cleanup confirmed."; }
                else summary = failure.getMessage();
            }
            catch (IOException failure) {
                if (canceled()) { outcome = RunState.CANCELED; summary = "Execution was canceled; owned process cleanup confirmed."; }
                else if (System.nanoTime() >= deadline) summary = "Provider operation exceeded its configured deadline";
                else summary = "Provider process could not start or its protocol channel failed.";
            }
            catch (RuntimeException failure) { if (observerFailed) observedFailure = failure; }
            finally {
                finished.set(true);
                if (watchdog != null) watchdog.interrupt();
                try {
                    if (process != null && !process.stop()) throw new RuntimeCleanupException("Provider cleanup was not confirmed; retain the workspace guard.");
                    afterStop();
                } finally { if (interrupted) Thread.currentThread().interrupt(); }
            }
            if (observedFailure != null) throw observedFailure;
            // A provider result is provisional until cleanup completes. Cancellation or a deadline
            // observed while stopping the process must not be published as a successful task.
            if (outcome == RunState.SUCCEEDED && (canceled() || Thread.currentThread().isInterrupted())) {
                outcome = RunState.CANCELED;
                summary = "Execution was canceled; owned process cleanup confirmed.";
            }
            if (outcome == RunState.SUCCEEDED && System.nanoTime() >= deadline) {
                outcome = RunState.FAILED;
                summary = "Provider operation exceeded its configured deadline";
            }
            if (truncated) summary += " Retained output reached its configured limit.";
            run = run.transitionTo(outcome, now());
            emit(EventType.RUN_FINISHED, new EventPayload.RunFinished(outcome, summary));
            return run;
        }
        void launch(List<String> command, Map<String, String> environment) throws IOException {
            synchronized (processGate) {
                check(); process = new JsonProcess(command, workspace, environment);
                // A provider can stop reading its pipe while a large request is being written.
                // This watcher is independent of the writer/observer thread and kills only owned
                // processes, releasing that write before any terminal result can be published.
                watchdog = Thread.ofVirtual().start(() -> {
                    try {
                        while (!finished.get()) {
                            if (canceled() || System.nanoTime() >= deadline) { process.stop(); return; }
                            Thread.sleep(25);
                        }
                    } catch (InterruptedException ignored) { }
                });
            }
        }
        void start(String thread) {
            emit(EventType.RUNTIME_STARTED, new EventPayload.RuntimeStarted(owner.version, process.pid(), thread,
                    options.model() == null ? "provider-default" : options.model()));
            deadline = System.nanoTime() + options.runTimeout().toNanos();
        }
        void check() {
            if (canceled()) throw new Canceled();
            if (System.nanoTime() >= deadline) throw new ProviderException("Provider operation exceeded its configured deadline");
        }
        boolean canceled() { return caller.isCancellationRequested() || localCancel.isCancellationRequested() || closed.get(); }
        CancellationToken token() { return () -> canceled() || System.nanoTime() >= deadline; }
        JsonNode receive() throws InterruptedException { check(); return process.poll(); }
        void send(JsonNode node) throws IOException { check(); process.write(node); }
        String retain(String text) {
            int length = Math.min(remaining, text.length());
            remaining -= length; truncated |= length < text.length();
            return text.substring(0, length);
        }
        void text(String text) { if (!text.isEmpty() && remaining > 0) emit(EventType.TEXT_DELTA, new EventPayload.TextDelta(retain(text))); }
        void tool(String id, String tool, String status, String detail, String output) {
            String retained = retain(output);
            emit(EventType.TOOL_UPDATED, new EventPayload.ToolUpdated(id, tool, status, clip(detail, 2048), retained, null, retained.length() < output.length()));
        }
        void artifact(String name, String content, String provenance) {
            String retained = retain(content);
            emit(EventType.ARTIFACT, new EventPayload.Artifact(name, "application/json", retained, retained.length() < content.length(), provenance));
        }
        boolean approve(String id, String operation, String description) {
            check();
            if (description.length() > Math.min(131072, options.maxOutputChars())) return false;
            boolean allowed = approvals.approve(new RuntimeApproval(id, operation, description), token());
            check(); return allowed;
        }
        void emit(EventType type, EventPayload payload) {
            try { observer.accept(new RuntimeEvent(UUID.randomUUID(), request.runId(), ++sequence, now(), owner.id, 1, type, payload)); }
            catch (RuntimeException failure) { observerFailed = true; throw failure; }
        }
        private Instant now() { Instant now = Instant.now(); if (now.isAfter(time)) time = now; return time; }
    }
    static ObjectNode object() { return JsonProcess.JSON.createObjectNode(); }
    static String identifier(JsonNode node) {
        if (!node.isTextual() || node.textValue().isBlank() || node.textValue().length() > 512)
            throw new ProviderException("Provider returned an invalid protocol identity");
        return node.textValue();
    }
    static String clip(String text, int maximum) { return text.substring(0, Math.min(maximum, text.length())); }
    static final class Canceled extends RuntimeException { }
}
