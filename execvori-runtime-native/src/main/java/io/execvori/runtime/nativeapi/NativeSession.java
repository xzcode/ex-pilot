package io.execvori.runtime.nativeapi;

import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.runtime.spi.ApprovalHandler;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RunRequest;
import io.execvori.runtime.spi.RunImage;
import io.execvori.runtime.spi.RuntimeCleanupException;
import io.execvori.runtime.spi.RuntimeEvent;
import io.execvori.runtime.spi.RuntimeJournal;
import io.execvori.runtime.spi.RuntimeApproval;
import io.execvori.runtime.spi.RuntimePauseException;
import io.execvori.runtime.spi.RuntimeSession;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Sequential native execution with explicit checkpoint continuation and no implicit request replay. */
final class NativeSession implements RuntimeSession {
    private final NativeRuntime owner;
    private final NativeOptions options;
    private final Path workspace;
    private final Session metadata;
    private final Supplier<NativeModel> models;
    private final String binding;
    private final String resumeImage;
    private final RepositoryContext repository;
    private final AtomicBoolean resumed = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicReference<Execution> active = new AtomicReference<>();

    NativeSession(NativeRuntime owner, NativeOptions options, Path workspace, Session metadata,
                  Supplier<NativeModel> models, String binding, String resumeImage, RepositoryContext repository) {
        this.owner = owner; this.options = options; this.workspace = workspace; this.metadata = metadata;
        this.models = models; this.binding = binding; this.resumeImage = resumeImage;
        this.repository = repository;
    }

    @Override public Session session() { return metadata; }

    @Override public Run execute(RunRequest request, Consumer<RuntimeEvent> observer, CancellationToken cancellation) {
        return execute(request, observer, cancellation, (approval, token) -> false);
    }

    @Override public Run execute(RunRequest request, Consumer<RuntimeEvent> observer, CancellationToken cancellation,
                                 ApprovalHandler approvals) {
        return execute(request, observer, cancellation, approvals, RuntimeJournal.TRANSIENT);
    }

    @Override public Run execute(RunRequest request, Consumer<RuntimeEvent> observer, CancellationToken cancellation,
                                 ApprovalHandler approvals, RuntimeJournal journal) {
        return executeWithImages(request, List.of(), observer, cancellation, approvals, journal);
    }

    @Override public Run executeWithImages(RunRequest request, List<RunImage> images,
                                           Consumer<RuntimeEvent> observer, CancellationToken cancellation,
                                           ApprovalHandler approvals) {
        return executeWithImages(request, images, observer, cancellation, approvals, RuntimeJournal.TRANSIENT);
    }

    @Override public Run executeWithImages(RunRequest request, List<RunImage> images,
                                           Consumer<RuntimeEvent> observer, CancellationToken cancellation,
                                           ApprovalHandler approvals, RuntimeJournal journal) {
        Objects.requireNonNull(request); Objects.requireNonNull(observer); Objects.requireNonNull(cancellation);
        Objects.requireNonNull(approvals); Objects.requireNonNull(journal);
        if (closed.get()) throw new IllegalStateException("Native session is closed");
        Execution execution = new Execution(request, RunImage.reviewedList(images), observer, cancellation, approvals, journal);
        if (!active.compareAndSet(null, execution)) throw new IllegalStateException("A session permits only one active run");
        try {
            if (resumeImage != null && !resumed.compareAndSet(false, true))
                throw new IllegalStateException("A native recovery image may be used only once per resumed session");
            if (closed.get()) execution.stop();
            return execution.execute();
        } finally { active.compareAndSet(execution, null); }
    }

    @Override public void cancel() {
        Execution execution = active.get();
        if (execution != null) execution.stop();
    }

    @Override public void close() {
        closed.set(true); cancel(); owner.forget(this);
    }

    private final class Execution {
        private final RunRequest request;
        private final Consumer<RuntimeEvent> observer;
        private final CancellationToken caller;
        private final ApprovalHandler approvals;
        private final RuntimeJournal journal;
        private final AtomicBoolean canceled = new AtomicBoolean();
        private final AtomicReference<NativeModel> model = new AtomicReference<>();
        private final AtomicReference<NativeToolset> tools = new AtomicReference<>();
        private final NativeContext context;
        private Run run;
        private long sequence;
        private Instant timestamp = Instant.now();
        private final long started = System.nanoTime();
        private final long remainingNanos;
        private boolean observerFailed;
        private boolean operationInFlight;

        Execution(RunRequest request, List<RunImage> images, Consumer<RuntimeEvent> observer, CancellationToken caller,
                  ApprovalHandler approvals, RuntimeJournal journal) {
            this.request = request; this.observer = observer; this.caller = caller; this.approvals = approvals; this.journal = journal;
            String bound = NativeContext.imageBinding(binding, images);
            context = resumeImage == null ? NativeContext.fresh(request.prompt(), bound, options)
                    : NativeContext.restore(resumeImage, bound, options);
            context.attachImages(binding, images);
            context.attachRepository(repository);
            if (!context.prompt.equals(request.prompt())) throw new IllegalArgumentException("A native continuation must retain its original prompt");
            remainingNanos = options.runTimeout().toNanos() - context.elapsedNanos;
            this.run = Run.queued(request.runId(), metadata.id(), timestamp);
        }

        Run execute() {
            RunState result = RunState.FAILED;
            String summary = "Native execution failed.";
            RuntimeException callbackFailure = null;
            try {
                checkStop();
                if (!binding.equals(NativeContext.binding(workspace, options)))
                    throw new NativeModelException("The native workspace identity changed before execution");
                run = run.transitionTo(RunState.RUNNING, now());
                emit(EventType.STATE_CHANGED, new EventPayload.StateChanged(RunState.QUEUED, RunState.RUNNING));
                NativeToolset activeTools = new NativeToolset(workspace, options, repository);
                tools.set(activeTools);
                save();
                harnessArtifact("native-task-plan.json", context.harness.planJson());
                harnessArtifact("native-correction.json", context.harness.correctionJson());
                if (context.harness.stopped) throw new BudgetExceeded(context.harness.reason);
                if (context.phase != NativeContext.Phase.COMPLETE) prepareExtensions(activeTools);
                List<NativeModel.ToolDefinition> definitions = activeTools.definitions();
                while (true) {
                    checkStop();
                    activeTools.assertCurrent();
                    if (context.harness.stopped) throw new BudgetExceeded(context.harness.reason);
                    if (context.phase == NativeContext.Phase.COMPLETE) {
                        result = RunState.SUCCEEDED;
                        summary = "Native model completed after " + context.modelTurns + " model turns and "
                                + context.completedTools + " tool calls across this checkpoint lineage.";
                        break;
                    }
                    if (context.phase == NativeContext.Phase.TOOLS_READY) {
                        List<NativeModel.ToolCall> batch = context.pendingCalls();
                        for (NativeModel.ToolCall call : batch) activeTools.validate(call);
                        while (context.phase == NativeContext.Phase.TOOLS_READY) {
                            NativeModel.ToolCall call = batch.get(context.nextTool);
                            checkStop();
                            if (context.harness.deniedReplay(call)) {
                                save();
                                harnessArtifact("native-correction.json", context.harness.correctionJson());
                                emit(EventType.TOOL_UPDATED, new EventPayload.ToolUpdated(call.id(), call.name(), "blocked",
                                        context.harness.reason, "", null, false));
                                throw new BudgetExceeded(context.harness.reason);
                            }
                            begin("tool-" + call.id(), "tool", "Native " + call.name() + " (" + call.id() + ")");
                            emit(EventType.TOOL_UPDATED, new EventPayload.ToolUpdated(call.id(), call.name(), "started",
                                    "Executing the scoped native tool request.", "", null, false));
                            AtomicBoolean denied = new AtomicBoolean();
                            ApprovalHandler decisions = new ApprovalHandler() {
                                @Override public boolean approve(RuntimeApproval approval, CancellationToken token) {
                                    boolean allowed = approvals.approve(approval, token);
                                    if (!allowed) denied.set(true);
                                    return allowed;
                                }
                                @Override public boolean authorizeRead(RuntimeApproval approval, CancellationToken token) {
                                    boolean allowed = approvals.authorizeRead(approval, token);
                                    if (!allowed) denied.set(true);
                                    return allowed;
                                }
                            };
                            NativeTools.ToolResult outcome = call.name().equals("update_plan")
                                    ? context.harness.updatePlan(call)
                                    : activeTools.execute(call, decisions, this::stopped, this::toolEvent);
                            checkStop();
                            String retained = retain(outcome.content());
                            boolean truncated = outcome.truncated() || retained.length() < outcome.content().length();
                            emit(EventType.TOOL_UPDATED, new EventPayload.ToolUpdated(call.id(), call.name(),
                                    outcome.error() ? "failed" : "completed", outcome.error() ? "Tool returned a refusal or failure." : "Tool completed.",
                                    retained, outcome.exitCode(), truncated));
                            if (truncated) throw new BudgetExceeded("Tool output was truncated; no further model request or tool was executed.");
                            context.appendToolResult(call, outcome);
                            if (call.name().equals("load_skill") && !outcome.error())
                                context.activateSkill(activeTools.skillName(call));
                            if (denied.get()) context.harness.denied(call);
                            else if (outcome.error()) context.harness.failed("TOOL_FAILURE", call,
                                    outcome.content() + "\nexitCode=" + outcome.exitCode());
                            complete("tool-" + call.id());
                            if (call.name().equals("update_plan") && !outcome.error())
                                harnessArtifact("native-task-plan.json", context.harness.planJson());
                            if (outcome.error()) harnessArtifact("native-correction.json", context.harness.correctionJson());
                            if (context.harness.stopped) throw new BudgetExceeded(context.harness.reason);
                        }
                        continue;
                    }
                    if (context.modelTurns >= options.maxTurns()) throw new BudgetExceeded("The model-turn budget is exhausted.");
                    long remaining = options.maxReportedTokens() - context.totalTokens;
                    if (remaining <= 0) throw new BudgetExceeded("The reported-token budget is exhausted.");
                    int completion = (int) Math.min(options.maxCompletionTokens(), remaining);
                    int beforeBytes = context.requestBytes(options, definitions, completion);
                    if (context.compact(options, definitions, completion)) {
                        emit(EventType.TOOL_UPDATED, new EventPayload.ToolUpdated("context-" + context.compactions, "context", "compacted",
                                "Earlier completed exchanges were compacted locally; " + context.compactedTurns
                                        + " turns are represented as untrusted observations. Budgets and call identities are retained.", "", null, false));
                        save();
                    }
                    harnessArtifact("native-context-budget.json", context.budgetJson(options, definitions, completion, beforeBytes));
                    int turnNumber = context.modelTurns + 1;
                    context.harness.nextModelTurn();
                    begin("model-" + turnNumber, "model", "Native model turn " + turnNumber);
                    emit(EventType.TOOL_UPDATED, new EventPayload.ToolUpdated("model-" + turnNumber, "model", "started",
                            "Requesting native model turn " + turnNumber + ".", "", null, false));
                    NativeModel activeModel = model.get();
                    if (activeModel == null) {
                        activeModel = Objects.requireNonNull(models.get(), "model");
                        model.set(activeModel);
                    }
                    NativeModel.Turn turn = activeModel.streamWithImages(context.messages(), context.images(), definitions, completion, this::text, this::stopped);
                    checkStop();
                    activeTools.assertCurrent();
                    if (turn.usage().totalTokens() > Long.MAX_VALUE - context.totalTokens)
                        throw new NativeModelException("Native model usage exceeds the accounting range");
                    context.modelTurns = turnNumber;
                    context.totalTokens += turn.usage().totalTokens();
                    emit(EventType.MODEL_USAGE, new EventPayload.ModelUsage(turnNumber, turn.usage().promptTokens(),
                            turn.usage().completionTokens(), turn.usage().totalTokens(), context.totalTokens));
                    emit(EventType.TOOL_UPDATED, new EventPayload.ToolUpdated("model-" + turnNumber, "model", "completed",
                            "Received a complete accounted model turn.", "", null, false));
                    if (context.totalTokens > options.maxReportedTokens())
                        throw new BudgetExceeded("Provider-reported usage exceeded the token budget; no tools from this response were executed.");
                    String preflightFailure = null;
                    NativeModel.ToolCall rejectedCall = null;
                    if (turn.toolCalls().isEmpty()) {
                        if (turn.text().isBlank()) throw new NativeModelException("The model returned no final answer or tool call");
                    } else {
                        if (turnNumber == options.maxTurns())
                            throw new BudgetExceeded("The model-turn budget leaves no follow-up turn; the proposed tools were not executed.");
                        if (context.totalTokens == options.maxReportedTokens() || context.outputRemaining == 0)
                            throw new BudgetExceeded("The remaining budget cannot retain a tool result and follow-up; the proposed tools were not executed.");
                        if (turn.toolCalls().size() > 32 || turn.toolCalls().size() > options.maxToolCalls() - context.completedTools)
                            throw new BudgetExceeded("The tool-call budget would be exceeded; the proposed batch was not executed.");
                        for (NativeModel.ToolCall call : turn.toolCalls()) {
                            if (!call.id().matches("[A-Za-z0-9_-]{1,128}") || !call.name().matches("[A-Za-z0-9_-]{1,64}")
                                    || !context.seenCallIds.add(call.id()))
                                throw new NativeModelException("Tool call identities must be valid and unique throughout a checkpoint lineage");
                            if (definitions.stream().noneMatch(definition -> definition.name().equals(call.name()))
                                    || !NativeHarness.hasCompleteArguments(call))
                                throw new NativeModelException("Native model returned an undeclared tool or damaged tool-argument JSON");
                        }
                        for (NativeModel.ToolCall call : turn.toolCalls()) {
                            try { activeTools.validate(call); }
                            catch (NativeTools.ArgumentSchemaException invalid) {
                                // Continue checking the batch: an earlier schema mismatch must not
                                // mask a later workspace, allowlist, source or protocol refusal.
                                if (preflightFailure == null) { preflightFailure = invalid.getMessage(); rejectedCall = call; }
                            }
                        }
                    }
                    context.appendModelTurn(turn);
                    if (preflightFailure != null) {
                        context.harness.rejected(turn.toolCalls());
                        context.harness.failed("PREFLIGHT_REJECTED", rejectedCall, preflightFailure);
                        String feedback = NativeHarness.PREFLIGHT_REFUSAL + preflightFailure
                                + ". Review the declared schema and use new call identities for a corrected request; permissions are unchanged.";
                        for (NativeModel.ToolCall call : turn.toolCalls()) {
                            String retained = retain(feedback);
                            if (retained.length() != feedback.length())
                                throw new BudgetExceeded("The output budget cannot retain the complete preflight refusal.");
                            NativeTools.ToolResult refusal = new NativeTools.ToolResult(feedback, true, null, false);
                            context.appendToolResult(call, refusal);
                            emit(EventType.TOOL_UPDATED, new EventPayload.ToolUpdated(call.id(), call.name(), "refused",
                                    "The complete tool batch was refused before any execution or approval.", retained, null, false));
                        }
                    }
                    complete("model-" + turnNumber);
                    if (preflightFailure != null) harnessArtifact("native-correction.json", context.harness.correctionJson());
                }
            } catch (RuntimePauseException | RuntimeCleanupException interrupted) {
                throw interrupted;
            } catch (RuntimeException failure) {
                if (observerFailed) callbackFailure = failure;
                else if (isCanceled()) {
                    result = RunState.CANCELED;
                    summary = "Native execution canceled; local HTTP activity and owned commands were stopped. Remote provider generation or billing is not acknowledged.";
                } else if (expired()) summary = "The native execution wall-time budget expired.";
                else if (failure instanceof BudgetExceeded || failure instanceof NativeModelException
                        || failure instanceof NativeTools.ToolException || failure instanceof RepositoryContext.ContextException)
                    summary = failure.getMessage();
                else summary = "Native execution or the approval callback failed.";
            } finally {
                RuntimeException cleanupFailure = null;
                NativeModel activeModel = model.getAndSet(null);
                try { if (activeModel != null) activeModel.close(); }
                catch (RuntimeException uncertain) { cleanupFailure = uncertain; }
                NativeToolset activeTools = tools.getAndSet(null);
                try { if (activeTools != null) activeTools.close(); }
                catch (RuntimeException uncertain) { cleanupFailure = uncertain; }
                if (cleanupFailure != null) throw new RuntimeCleanupException("Native local activity cleanup could not be confirmed; workspace execution remains blocked.");
            }
            // Stopping local processes cannot establish the outcome of an already-started
            // operation (notably an MCP call whose response was lost). No terminal event may
            // release the durable workspace guard until that operation has a committed outcome.
            // This applies to ordinary tool/model errors and cancellation as well as callbacks.
            if (operationInFlight && journal != RuntimeJournal.TRANSIENT)
                throw new RuntimeCleanupException("Native operation completion could not be confirmed; review the pending operation and reconcile the workspace before further execution.");
            if (callbackFailure != null) throw callbackFailure;
            if (result == RunState.SUCCEEDED && isCanceled()) {
                result = RunState.CANCELED;
                summary = "Native execution canceled after its local work stopped.";
            }
            if (result == RunState.SUCCEEDED && expired()) {
                result = RunState.FAILED;
                summary = "The native execution wall-time budget expired.";
            }
            run = run.transitionTo(result, now());
            emit(EventType.RUN_FINISHED, new EventPayload.RunFinished(result, summary));
            return run;
        }

        private void prepareExtensions(NativeToolset activeTools) {
            for (var entry : new TreeMap<>(options.mcp().servers()).entrySet()) {
                checkStop(); activeTools.assertCurrent();
                String id = entry.getKey(); McpOptions.Server server = entry.getValue();
                String executableSha256 = McpClient.executableSha256(server);
                String operation = "mcp-start-" + UUID.randomUUID();
                var json = new com.fasterxml.jackson.databind.ObjectMapper();
                String description = "Start configured MCP server: " + id + "\nWorkspace: " + workspace
                        + "\nExact argv (JSON): " + json.valueToTree(server.argv())
                        + "\nExecutable SHA-256: " + executableSha256
                        + "\nAllowed tools: " + json.valueToTree(server.allowedTools().stream().sorted().toList())
                        + "\nForwarded environment variable names: " + json.valueToTree(server.environment().stream().sorted().toList())
                        + "\nProtocol: stdio / MCP 2025-11-25"
                        + "\n\nThis is a trusted host program, not an OS sandbox. Startup can itself read or change host files,"
                        + " access the network or use its own credentials. Its dependencies and startup effects cannot be inferred"
                        + " from the tool list. Approve only a program and workspace you trust. Every later tool call needs separate approval.";
                if (description.length() > 65_536)
                    throw new NativeTools.ToolException("The MCP server start cannot fit in an approval");
                boolean approved = approvals.approve(new RuntimeApproval(operation, "mcpServerStart", description), this::stopped);
                checkStop(); activeTools.assertCurrent();
                if (!approved) throw new NativeTools.ToolException("The MCP server start was denied; no program was launched");
                begin(operation, "mcp", "Start and discover explicitly reviewed MCP server " + id);
                activeTools.openServer(id, executableSha256, this::stopped, this::toolEvent);
                complete(operation);
            }
            String catalog = activeTools.catalogSha256();
            if (!context.mcpCatalogSha256.isEmpty() && !context.mcpCatalogSha256.equals(catalog))
                throw new NativeTools.ToolException("The discovered MCP catalog changed; no model request or tool call was executed");
            context.mcpCatalogSha256 = catalog;
            if (!catalog.isEmpty()) {
                emit(EventType.ARTIFACT, new EventPayload.Artifact("native-mcp-catalog.json", "application/json",
                        activeTools.catalogEvidence(), false, "Approved MCP startup; discovered allowlisted tool identities and definition hashes"));
                save();
            }
            if (options.context().enabled()) {
                var manifest = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode()
                        .put("snapshotSha256", repository.digest());
                var sources = manifest.putArray("instructions");
                repository.instructions().forEach(source -> sources.addObject().put("path", source.path())
                        .put("scope", source.scope()).put("sha256", source.sha256()));
                var skills = manifest.putArray("skills");
                repository.skills().forEach(source -> skills.addObject().put("name", source.name()).put("version", source.version())
                        .put("path", source.path()).put("sha256", source.sha256()));
                emit(EventType.ARTIFACT, new EventPayload.Artifact("native-source-manifest.json", "application/json", manifest.toString(),
                        false, "Pinned local source identities; instruction text remains subordinate to runtime policy and the user task"));
            }
        }

        private void save() {
            try { journal.save(context.checkpoint(System.nanoTime() - started)); }
            catch (RuntimePauseException | RuntimeCleanupException interrupted) { throw interrupted; }
            catch (RuntimeException failure) { observerFailed = true; throw failure; }
        }
        private void harnessArtifact(String name, String content) {
            emit(EventType.ARTIFACT, new EventPayload.Artifact(name, "application/json", content, false, NativeHarness.PROVENANCE));
        }
        private void begin(String id, String kind, String description) {
            checkStop();
            try { journal.begin(id, kind, description); operationInFlight = true; }
            catch (RuntimePauseException | RuntimeCleanupException interrupted) { throw interrupted; }
            catch (RuntimeException failure) { observerFailed = true; throw failure; }
        }
        private void complete(String id) {
            try {
                journal.complete(id, context.checkpoint(System.nanoTime() - started));
                operationInFlight = false;
            } catch (RuntimePauseException | RuntimeCleanupException interrupted) { throw interrupted; }
            catch (RuntimeException failure) {
                throw new RuntimeCleanupException("Native operation checkpoint could not be committed; review the interrupted workspace before further execution.");
            }
        }
        private void stop() { canceled.set(true); }
        private boolean isCanceled() { return canceled.get() || caller.isCancellationRequested() || Thread.currentThread().isInterrupted(); }
        private boolean expired() { return System.nanoTime() - started >= remainingNanos; }
        private boolean stopped() { return isCanceled() || expired(); }
        private void checkStop() {
            if (isCanceled()) throw new CancellationException("Native execution canceled");
            if (expired()) throw new BudgetExceeded("The native execution wall-time budget expired.");
        }
        private void text(String value) {
            checkStop();
            if (value.length() > context.outputRemaining) throw new BudgetExceeded("The retained-output budget was exhausted.");
            if (!value.isEmpty()) {
                context.outputRemaining -= value.length();
                emit(EventType.TEXT_DELTA, new EventPayload.TextDelta(value));
            }
        }
        private String retain(String value) {
            int length = Math.min(context.outputRemaining, value.length());
            if (length > 0 && length < value.length() && Character.isHighSurrogate(value.charAt(length - 1))) --length;
            context.outputRemaining -= length;
            return value.substring(0, length);
        }
        private void toolEvent(EventPayload payload) {
            if (payload instanceof EventPayload.RuntimeStarted) emit(EventType.RUNTIME_STARTED, payload);
            else if (payload instanceof EventPayload.Artifact) emit(EventType.ARTIFACT, payload);
            else if (payload instanceof EventPayload.ToolUpdated) emit(EventType.TOOL_UPDATED, payload);
            else throw new IllegalArgumentException("Unsupported native tool event");
        }
        private Instant now() {
            Instant value = Instant.now();
            if (value.isAfter(timestamp)) timestamp = value;
            return timestamp;
        }
        private void emit(EventType type, EventPayload payload) {
            try { observer.accept(new RuntimeEvent(java.util.UUID.randomUUID(), request.runId(), ++sequence, now(),
                    NativeRuntime.ID, 1, type, payload)); }
            catch (RuntimeException failure) { observerFailed = true; throw failure; }
        }
    }

    private static final class BudgetExceeded extends RuntimeException {
        BudgetExceeded(String message) { super(message); }
    }
}
