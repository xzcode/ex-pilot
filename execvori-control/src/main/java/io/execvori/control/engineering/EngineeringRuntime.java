package io.execvori.control.engineering;

import static io.execvori.control.engineering.EngineeringProtocol.*;
import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.runtime.spi.AgentRuntime;
import io.execvori.runtime.spi.ApprovalHandler;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RunRequest;
import io.execvori.runtime.spi.RuntimeApproval;
import io.execvori.runtime.spi.RuntimeAvailability;
import io.execvori.runtime.spi.RuntimeCapability;
import io.execvori.runtime.spi.RuntimeCheckpoint;
import io.execvori.runtime.spi.RuntimeCleanupException;
import io.execvori.runtime.spi.RuntimeDescriptor;
import io.execvori.runtime.spi.RuntimeEvent;
import io.execvori.runtime.spi.RuntimeJournal;
import io.execvori.runtime.spi.RuntimeSession;
import io.execvori.runtime.spi.SessionRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** Executes one persisted immutable plan. No model, automatic retry, continuation or detached integration. */
public final class EngineeringRuntime implements AgentRuntime {
    public static final String ID = RUNTIME_ID;
    private static final String VERSION = "0.10.0";
    private final EngineeringCatalog catalog;
    private final EngineeringStore store;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Set<EngineeringSession> sessions = ConcurrentHashMap.newKeySet();

    public EngineeringRuntime(EngineeringCatalog catalog, EngineeringStore store) {
        this.catalog = Objects.requireNonNull(catalog); this.store = Objects.requireNonNull(store);
    }

    @Override public RuntimeDescriptor descriptor() {
        return new RuntimeDescriptor(ID, "Engineering automation (explicit approved plans)", VERSION,
                Set.of(RuntimeCapability.CANCELLATION, RuntimeCapability.APPROVALS, RuntimeCapability.TOOL_EVENTS,
                        RuntimeCapability.WORKSPACE_EXECUTION, RuntimeCapability.DURABLE_OPERATIONS));
    }
    @Override public RuntimeAvailability availability() {
        return new RuntimeAvailability(ID, catalog.enabled() && !closed.get(), VERSION,
                catalog.enabled() ? "Fixed engineering profiles are configured. Each step requires approval; external credentials and destinations are unverified."
                        : "Engineering automation is disabled by the operator.");
    }
    @Override public RuntimeSession openSession(SessionRequest request) {
        Objects.requireNonNull(request);
        if (closed.get() || !catalog.enabled()) throw new IllegalStateException("Engineering runtime is unavailable");
        EngineeringSession session = new EngineeringSession(request);
        sessions.add(session);
        if (closed.get()) { session.close(); throw new IllegalStateException("Engineering runtime is closed"); }
        return session;
    }
    @Override public void close() {
        closed.set(true); sessions.forEach(EngineeringSession::close); sessions.clear();
    }

    private final class EngineeringSession implements RuntimeSession {
        private final Session metadata;
        private final Path workspace;
        private final AtomicBoolean sessionClosed = new AtomicBoolean();
        private final AtomicReference<Attempt> active = new AtomicReference<>();
        EngineeringSession(SessionRequest request) {
            workspace = EngineeringGit.canonical(request.project().workspace());
            metadata = new Session(UUID.randomUUID(), request.project().id(), ID, Instant.now());
        }
        @Override public Session session() { return metadata; }
        @Override public Run execute(RunRequest request, Consumer<RuntimeEvent> observer, CancellationToken cancellation) {
            throw new IllegalStateException("Engineering execution requires its durable plan and approval journal");
        }
        @Override public Run execute(RunRequest request, Consumer<RuntimeEvent> observer, CancellationToken cancellation, ApprovalHandler approvals) {
            throw new IllegalStateException("Engineering execution requires its durable plan and operation journal");
        }
        @Override public Run execute(RunRequest request, Consumer<RuntimeEvent> observer, CancellationToken cancellation,
                                     ApprovalHandler approvals, RuntimeJournal journal) {
            Objects.requireNonNull(request); Objects.requireNonNull(observer); Objects.requireNonNull(cancellation);
            Objects.requireNonNull(approvals); Objects.requireNonNull(journal);
            if (journal == RuntimeJournal.TRANSIENT) throw new IllegalArgumentException("Engineering execution cannot use a transient operation journal");
            if (sessionClosed.get()) throw new IllegalStateException("Engineering session is closed");
            Execution binding = store.findExecutionForRun(request.runId()).orElseThrow(() -> new IllegalArgumentException("No immutable engineering plan is bound to this run"));
            if (binding.runState() != RunState.RUNNING) throw new IllegalArgumentException("Only the claimed running engineering attempt may execute its plan");
            if (!binding.projectId().equals(metadata.projectId()) || !binding.snapshot().workspace().equals(workspace.toString()))
                throw new IllegalArgumentException("The engineering run does not match this authorized workspace");
            Attempt attempt = new Attempt(request, binding, observer, cancellation, approvals, journal);
            if (!active.compareAndSet(null, attempt)) throw new IllegalStateException("Engineering sessions permit one active plan");
            try { if (sessionClosed.get()) attempt.canceled.set(true); return attempt.execute(); }
            finally { active.compareAndSet(attempt, null); }
        }
        @Override public void cancel() { Attempt attempt = active.get(); if (attempt != null) attempt.canceled.set(true); }
        @Override public void close() { sessionClosed.set(true); cancel(); sessions.remove(this); }

        private final class Attempt {
            private final Execution binding;
            private final PlanSnapshot snapshot;
            private final EngineeringCatalog.Profile profile;
            private final EngineeringCatalog.Plan plan;
            private final Consumer<RuntimeEvent> observer;
            private final CancellationToken caller;
            private final ApprovalHandler approvals;
            private final RuntimeJournal journal;
            private final AtomicBoolean canceled = new AtomicBoolean();
            private final List<StepResult> results = new ArrayList<>();
            private Run run;
            private long sequence;
            private Instant timestamp = Instant.now();
            private boolean pending;
            private int completed;

            Attempt(RunRequest request, Execution binding, Consumer<RuntimeEvent> observer, CancellationToken caller,
                    ApprovalHandler approvals, RuntimeJournal journal) {
                this.binding = binding; snapshot = binding.snapshot(); profile = catalog.profile(binding.profileId());
                plan = EngineeringCatalog.decode(snapshot.plan()); this.observer = observer; this.caller = caller;
                this.approvals = approvals; this.journal = journal; run = Run.queued(request.runId(), metadata.id(), timestamp);
            }

            Run execute() {
                try {
                    check(); validate();
                    run = run.transitionTo(RunState.RUNNING, now());
                    emit(EventType.STATE_CHANGED, new EventPayload.StateChanged(RunState.QUEUED, RunState.RUNNING));
                    journal.save(checkpoint("No action started"));
                    if (profile.kind() == Kind.PIPELINE) {
                        for (int i = 0; i < profile.steps().size(); i++) {
                            EngineeringCatalog.Command step = profile.steps().get(i);
                            if (!command(i + 1, step.stage(), step.argv(), plan.commands().get(i),
                                    EngineeringCatalog.commandEnvironment(step.environment()), step.environment().stream().sorted().toList(),
                                    step.timeoutSeconds(), step.maxOutputBytes(), false)) return finish(RunState.FAILED, "An engineering stage was denied or failed; successors were not executed.");
                        }
                        validate();
                    } else if (profile.kind() == Kind.GIT_COMMIT || profile.kind() == Kind.GIT_PUSH) {
                        var git = profile.git(); List<String> argv = profile.kind() == Kind.GIT_COMMIT
                                ? EngineeringGit.commitArgv(git.executable(), git.message())
                                : EngineeringGit.pushArgv(git.executable(), git.remote(), snapshot.sourceHead(), git.targetRef());
                        if (!command(1, profile.kind().name(), argv, plan.git(), EngineeringGit.environment(),
                                List.of("operator Git configuration and credential-helper policy; provider API variables excluded"),
                                git.timeoutSeconds(), git.maxOutputBytes(), true))
                            return finish(RunState.FAILED, "The Git action was denied; no successor was executed.");
                    } else if (!http()) {
                        return finish(RunState.FAILED, "The integration request was denied or returned a non-success HTTP status. No retry was sent.");
                    }
                    check(); saveEvidence();
                    return finish(RunState.SUCCEEDED, profile.kind() == Kind.CI || profile.kind() == Kind.DEPLOY
                            ? "One source-bound integration request was accepted. Remote job/deployment completion remains unverified and human review is required."
                            : "The approved engineering plan completed with retained evidence. Human review remains required.");
                } catch (RuntimeCleanupException uncertain) {
                    throw uncertain;
                } catch (RuntimeException failed) {
                    if (pending) throw new RuntimeCleanupException("An engineering operation started without a durably confirmed result. Inspect its effects; it will never be replayed automatically.");
                    if (isCanceled()) return finish(RunState.CANCELED, "Engineering execution canceled before another action started. Completed actions remain in history.");
                    return finish(RunState.FAILED, failed instanceof IllegalArgumentException ? failed.getMessage() : "Engineering plan execution failed before another action started.");
                }
            }

            private boolean command(int number, String stage, List<String> argv, EngineeringCatalog.Executable executable,
                                    Map<String, String> environment, List<String> environmentNames, long timeout, int maximum, boolean git) {
                String id = operation(number, stage); check(); validate(); EngineeringCatalog.requireExecutable(executable);
                String description = "Engineering " + stage + "\nPlan: " + binding.id() + "\nProfile: " + binding.profileId()
                        + "\nWorkspace: " + workspace + "\nSource commit: " + snapshot.sourceHead() + "\nSource SHA-256: " + snapshot.sourceSha256()
                        + "\nExact argv: " + argvJson(argv) + "\nExecutable SHA-256: " + executable.sha256()
                        + "\nEnvironment names: " + environmentNames + "\nDeadline: " + timeout + " seconds\nOutput limit: " + maximum + " bytes"
                        + (git ? "\nReviewed index SHA-256: " + plan.indexSha256() + "\nGit credential, trust and signing policies are preserved."
                        : "\nThis fixed command runs directly on the host and may execute workspace code, modify accessible files and access the network.")
                        + "\nThis approval authorizes this action once. An interrupted result cannot be replayed.";
                if (description.length() > 65536) throw new IllegalArgumentException("The complete engineering action exceeds its approval budget");
                if (!approvals.approve(new RuntimeApproval(id, "engineering" + stage, description), this::isCanceled)) { check(); return false; }
                check(); validate(); EngineeringCatalog.requireExecutable(executable);
                begin(id, stage);
                emit(EventType.TOOL_UPDATED, new EventPayload.ToolUpdated(id, stage, "started", "Executing the individually approved fixed action.", "", null, false));
                EngineeringProcessRunner.Result result = EngineeringProcessRunner.run(argv, workspace, environment, Duration.ofSeconds(timeout), maximum,
                        this::isCanceled, pid -> emit(EventType.RUNTIME_STARTED, new EventPayload.RuntimeStarted(VERSION, pid, id, "engineering:" + stage)));
                String extra = "";
                if (git) {
                    if (result.exitCode() != 0 || result.truncated())
                        throw new RuntimeCleanupException("Git did not return a complete success result; inspect local and remote effects before explicit reconciliation");
                    if (profile.kind() == Kind.GIT_COMMIT) {
                        String commit = EngineeringGit.verifyCommit(workspace, plan.git().path(), snapshot.sourceHead(), plan.indexSha256());
                        extra = "\nVerified commit: " + commit + "\nVerified parent: " + snapshot.sourceHead() + "\nVerified committed index SHA-256: " + plan.indexSha256();
                    } else {
                        validate(); extra = "\nRequested exact source: " + snapshot.sourceHead() + "\nRequested destination: " + profile.git().remote()
                                + "\nRequested branch ref: " + profile.git().targetRef() + "\nGit acknowledged this push; no future remote state is asserted.";
                    }
                } else validate();
                StepResult retained = new StepResult(id, stage, result.exitCode() == 0 && !result.truncated(), result.output() + extra,
                        result.exitCode(), result.truncated());
                results.add(retained); complete(id, stage + " exit " + result.exitCode());
                emit(EventType.TOOL_UPDATED, new EventPayload.ToolUpdated(id, stage, retained.success() ? "completed" : "failed",
                        "Observed process exit and confirmed local cleanup.", retained.output(), result.exitCode(), result.truncated()));
                return retained.success();
            }

            private boolean http() {
                String stage = profile.kind().name(), id = operation(1, stage); check(); validate();
                String description = "Engineering " + stage + "\nPlan: " + binding.id() + "\nWorkspace: " + workspace
                        + "\nMethod: POST\nFixed endpoint: " + profile.http().endpoint() + "\nSource commit: " + snapshot.sourceHead()
                        + "\nReviewed pipeline evidence SHA-256: " + plan.sourceEvidenceSha256()
                        + "\nExact source-bound body:\n" + plan.expandedBody() + "\nBody SHA-256: " + EngineeringCatalog.sha256(plan.expandedBody())
                        + "\nCredential environment variable name: " + profile.http().tokenEnvironment()
                        + "\nDeadline: " + profile.http().timeoutSeconds() + " seconds\nResponse byte limit: " + profile.http().maxResponseBytes()
                        + "\nOne request, no redirect or retry. Acceptance does not prove remote CI or deployment completion. Response bodies and headers are not retained.";
                if (description.length() > 65536) throw new IllegalArgumentException("The complete HTTP action exceeds its approval budget");
                if (!approvals.approve(new RuntimeApproval(id, "engineering" + stage, description), this::isCanceled)) { check(); return false; }
                check(); validate(); begin(id, stage);
                emit(EventType.TOOL_UPDATED, new EventPayload.ToolUpdated(id, stage, "started", "Sending one approved fixed POST request.", "", null, false));
                EngineeringHttp.Result result = EngineeringHttp.send(profile.http(), plan.expandedBody(), this::isCanceled);
                validate();
                StepResult retained = new StepResult(id, stage, result.accepted(), result.summary(), null, false);
                results.add(retained); complete(id, "Observed HTTP status " + result.status());
                emit(EventType.TOOL_UPDATED, new EventPayload.ToolUpdated(id, stage, result.accepted() ? "completed" : "failed",
                        "Observed a complete HTTP response; remote task completion is unverified.", result.summary(), null, false));
                return result.accepted();
            }

            private void validate() {
                catalog.validate(snapshot);
                if (binding.sourceExecutionId() != null) {
                    Execution source = store.findExecution(binding.sourceExecutionId()).orElseThrow(() -> new IllegalArgumentException("The reviewed source is unavailable"));
                    if (source.latestReview() == null || !source.latestReview().id().equals(binding.sourceReviewId())
                            || !source.evidenceSha256().equals(plan.sourceEvidenceSha256()))
                        throw new IllegalArgumentException("The source review changed after this integration plan was prepared");
                    catalog.validateReviewedSource(source);
                }
            }

            private void begin(String id, String stage) {
                check(); journal.begin(id, "engineering", stage + "; profile " + binding.profileId() + "; plan " + binding.id()
                        + "; source " + snapshot.sourceHead()); pending = true;
            }
            private void complete(String id, String outcome) {
                completed++;
                try { journal.complete(id, checkpoint(outcome)); pending = false; }
                catch (RuntimeException failure) { throw new RuntimeCleanupException("Engineering operation completion could not be committed; no automatic replay is allowed"); }
            }
            private RuntimeCheckpoint checkpoint(String outcome) {
                return new RuntimeCheckpoint("engineering-v1", "plan=" + binding.id() + "\nconfiguration=" + snapshot.configurationSha256()
                        + "\nsource=" + snapshot.sourceSha256() + "\ncompleted=" + completed + "\noutcome=" + outcome,
                        "Engineering plan checkpoint after " + completed + " completed actions; continuation is unsupported");
            }
            private void saveEvidence() {
                EngineeringGit.Source source = EngineeringGit.source(workspace, plan.git().path());
                StringBuilder report = new StringBuilder("# Engineering execution evidence\n\n")
                        .append("Execution: ").append(binding.id()).append("\nRun: ").append(run.id()).append("\nKind: ").append(profile.kind())
                        .append("\nProfile: ").append(binding.profileId()).append("\nConfiguration SHA-256: ").append(snapshot.configurationSha256())
                        .append("\nSource commit: ").append(snapshot.sourceHead()).append("\nInitial source SHA-256: ").append(snapshot.sourceSha256())
                        .append("\nObserved result HEAD: ").append(source.head()).append("\nResult source SHA-256: ").append(source.sha256())
                        .append("\nSource evidence SHA-256: ").append(plan.sourceEvidenceSha256()).append("\n\n")
                        .append("These are bounded observations of actual approved processes or one HTTP exchange. No model claims are used as verification. ")
                        .append("Ignored generated files are excluded from source identity. Host execution is not an OS sandbox. ")
                        .append("HTTP acceptance is not remote CI/deployment completion. Human review remains required.\n");
                for (StepResult step : results) {
                    report.append("\n## ").append(step.stage()).append("\n\nOperation: ").append(step.id()).append("\nObserved success: ")
                            .append(step.success()).append("\nExit code: ").append(step.exitCode()).append("\nTruncated: ").append(step.truncated())
                            .append("\nOutput SHA-256: ").append(EngineeringCatalog.sha256(step.output())).append("\n\n");
                    for (String line : step.output().split("\n", -1)) report.append("    ").append(line).append('\n');
                }
                String content = report.toString();
                if (content.getBytes(StandardCharsets.UTF_8).length > MAX_EVIDENCE_BYTES) throw new IllegalArgumentException("Engineering evidence exceeded its retained byte budget");
                Evidence evidence = new Evidence(binding.id(), EngineeringCatalog.sha256(content), source.sha256(), content, Instant.now());
                try { store.saveEngineeringEvidence(evidence); }
                catch (RuntimeException failure) { throw new RuntimeCleanupException("Engineering evidence could not be committed; inspect the completed actions before reconciliation"); }
                emit(EventType.ARTIFACT, new EventPayload.Artifact("engineering-evidence.md", "text/markdown", content, false,
                        "Actual approved engineering actions, source and output digests; human review required"));
            }
            private Run finish(RunState state, String summary) {
                run = run.transitionTo(state, now()); emit(EventType.RUN_FINISHED, new EventPayload.RunFinished(state, summary)); return run;
            }
            private boolean isCanceled() { return canceled.get() || sessionClosed.get() || closed.get() || caller.isCancellationRequested() || Thread.currentThread().isInterrupted(); }
            private void check() { if (isCanceled()) throw new CancellationException("Engineering execution canceled"); }
            private Instant now() { Instant now = Instant.now(); if (now.isAfter(timestamp)) timestamp = now; return timestamp; }
            private void emit(EventType type, EventPayload payload) {
                observer.accept(new RuntimeEvent(UUID.randomUUID(), run.id(), ++sequence, now(), ID, 1, type, payload));
            }
        }
    }

    private record StepResult(String id, String stage, boolean success, String output, Integer exitCode, boolean truncated) { }
    private static String operation(int number, String stage) { return "step-" + number + "-" + stage.toLowerCase(Locale.ROOT); }
    private static String argvJson(List<String> argv) {
        return argv.stream().map(value -> "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
                .collect(java.util.stream.Collectors.joining(", ", "[", "]"));
    }
}
