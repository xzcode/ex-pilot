package io.execvori.runtime.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.runtime.spi.ApprovalHandler;
import io.execvori.runtime.spi.CancellationSource;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RunRequest;
import io.execvori.runtime.spi.RunImage;
import io.execvori.runtime.spi.RuntimeApproval;
import io.execvori.runtime.spi.RuntimeCleanupException;
import io.execvori.runtime.spi.RuntimeEvent;
import io.execvori.runtime.spi.RuntimeSession;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

final class CodexSession implements RuntimeSession {
    private final CodexRuntime owner;
    private final CodexOptions options;
    private final Path workspace;
    private final Session metadata;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicReference<Execution> active = new AtomicReference<>();

    CodexSession(CodexRuntime owner, CodexOptions options, Path workspace, Session metadata) {
        this.owner = owner; this.options = options; this.workspace = workspace; this.metadata = metadata;
    }

    @Override public Session session() { return metadata; }

    @Override
    public Run execute(RunRequest request, Consumer<RuntimeEvent> observer, CancellationToken cancellation) {
        return execute(request, observer, cancellation, (approval, token) -> false);
    }

    @Override
    public Run execute(RunRequest request, Consumer<RuntimeEvent> observer, CancellationToken cancellation,
                       ApprovalHandler approvals) {
        return executeWithImages(request, List.of(), observer, cancellation, approvals);
    }

    @Override
    public Run executeWithImages(RunRequest request, List<RunImage> images, Consumer<RuntimeEvent> observer,
                                 CancellationToken cancellation, ApprovalHandler approvals) {
        var reviewed = RunImage.reviewedList(images);
        Objects.requireNonNull(request, "request"); Objects.requireNonNull(observer, "observer");
        Objects.requireNonNull(cancellation, "cancellation"); Objects.requireNonNull(approvals, "approvals");
        if (closed.get()) throw new IllegalStateException("Codex session is closed");
        Execution execution = new Execution(request, reviewed, observer, cancellation, approvals);
        if (!active.compareAndSet(null, execution)) throw new IllegalStateException("A session permits only one active run");
        try { return execution.execute(); }
        finally { active.compareAndSet(execution, null); }
    }

    @Override public void cancel() {
        Execution execution = active.get();
        if (execution != null) execution.localCancel.cancel();
    }

    @Override public void close() {
        closed.set(true);
        Execution execution = active.get();
        if (execution != null) execution.closeProcess();
        owner.forget(this);
    }

    private final class Execution {
        private final RunRequest request;
        private final List<RunImage> images;
        private final Consumer<RuntimeEvent> observer;
        private final CancellationToken callerCancellation;
        private final ApprovalHandler approvals;
        private final CancellationSource localCancel = new CancellationSource();
        private final Map<String, JsonNode> items = new HashMap<>();
        private final Map<String, Integer> proposalSizes = new HashMap<>();
        private final Set<String> completedItems = new HashSet<>();
        private final Map<String, String> approvalResponses = new HashMap<>();
        private final ArrayDeque<JsonNode> earlyNotifications = new ArrayDeque<>();
        private final Object processGate = new Object();
        private JsonRpcProcess rpc;
        private Path processState;
        private Run run;
        private long sequence;
        private long requestSequence;
        private long deadline;
        private Instant timestamp;
        private String threadId;
        private String turnId;
        private String turnOutcome;
        private String diff;
        private int outputRemaining;
        private boolean diffTruncated;
        private boolean outputTruncated;
        private boolean wasInterrupted;
        private boolean observerFailed;
        private boolean sawTurnStart;
        private int cachedProposalChars;

        Execution(RunRequest request, List<RunImage> images, Consumer<RuntimeEvent> observer, CancellationToken cancellation, ApprovalHandler approvals) {
            this.images = images;
            this.request = request; this.observer = observer; this.callerCancellation = cancellation; this.approvals = approvals;
            timestamp = Instant.now();
            run = Run.queued(request.runId(), metadata.id(), timestamp);
            outputRemaining = options.maxOutputChars();
        }

        Run execute() {
            RunState result = RunState.FAILED;
            String summary = "Codex execution failed.";
            RuntimeException observerFailure = null;
            try {
                checkCanceled();
                run = run.transitionTo(RunState.RUNNING, now());
                emit(EventType.STATE_CHANGED, new EventPayload.StateChanged(RunState.QUEUED, RunState.RUNNING));
                startProcess();
                deadline = System.nanoTime() + options.startupTimeout().toNanos();
                ObjectNode initialize = object();
                initialize.putObject("clientInfo").put("name", "execvori-ex").put("title", "Execvori EX").put("version", "0.3.0");
                initialize.putObject("capabilities").put("experimentalApi", false).put("requestAttestation", false);
                call("initialize", initialize);
                notify("initialized", null);
                ObjectNode read = object().put("includeLayers", false).put("cwd", workspace.toString());
                JsonNode config = call("config/read", read).path("config");
                ObjectNode skillsRequest = object();
                skillsRequest.putArray("cwds").add(workspace.toString());
                skillsRequest.put("forceReload", true);
                JsonNode skills = call("skills/list", skillsRequest);
                ObjectNode configOverrides = IsolationPolicy.threadConfig(config, skills, workspace);
                ObjectNode start = object().put("cwd", workspace.toString()).put("approvalPolicy", "on-request")
                        .put("sandbox", "workspace-write").put("ephemeral", true);
                start.set("config", configOverrides);
                if (options.model() != null) start.put("model", options.model());
                JsonNode thread = call("thread/start", start);
                IsolationPolicy.verifyThread(thread, workspace, config.path("approvals_reviewer"));
                threadId = identifier(thread.path("thread").path("id"), "thread");
                flushNotifications();
                ObjectNode mcp = object().put("threadId", threadId).put("limit", 1000).put("detail", "full");
                IsolationPolicy.verifyMcpStatus(call("mcpServerStatus/list", mcp));
                emit(EventType.RUNTIME_STARTED, new EventPayload.RuntimeStarted(owner.installedVersion(), rpc.pid(),
                        threadId, boundedIdentifier(thread.path("model").asText("unknown"))));
                deadline = System.nanoTime() + options.runTimeout().toNanos();
                ObjectNode turn = object().put("threadId", threadId).put("cwd", workspace.toString());
                turn.set("sandboxPolicy", IsolationPolicy.sandbox(workspace));
                var input = turn.putArray("input");
                input.addObject().put("type", "text").put("text", request.prompt()).putArray("text_elements");
                for (RunImage image : images) {
                    input.addObject().put("type", "image").put("url", image.dataUrl());
                }
                // Existing transport still rejects oversized frames; no omission or automatic retry.
                JsonNode accepted = call("turn/start", turn).path("turn");
                turnId = identifier(accepted.path("id"), "turn");
                if (!"inProgress".equals(accepted.path("status").asText())) {
                    throw new ProtocolException("Codex returned an invalid initial turn state");
                }
                flushNotifications();
                while (turnOutcome == null) {
                    checkCanceled(); checkDeadline();
                    JsonNode message = receive();
                    if (message != null) handle(message);
                }
                switch (turnOutcome) {
                    case "completed" -> { result = RunState.SUCCEEDED; summary = "Codex completed the matched turn."; }
                    case "interrupted" -> { result = RunState.CANCELED; summary = "Codex interrupted the matched turn."; }
                    case "failed" -> summary = "Codex reported a failed turn.";
                    default -> throw new ProtocolException("Codex returned an unsupported terminal turn state");
                }
            } catch (Canceled canceled) {
                result = RunState.CANCELED;
                summary = "Codex execution was canceled; owned process cleanup confirmed.";
                interruptTurn();
            } catch (ProtocolException failure) {
                if (canceled()) {
                    result = RunState.CANCELED;
                    summary = "Codex execution was canceled; owned process cleanup confirmed.";
                } else summary = failure.getMessage();
            } catch (IOException failure) {
                summary = "Codex could not start with the configured executable and local state directory.";
            } catch (RuntimeException failure) {
                if (observerFailed) observerFailure = failure instanceof ObserverFailure wrapped ? wrapped.original : failure;
                else if (canceled()) {
                    result = RunState.CANCELED;
                    summary = "Codex execution was canceled; owned process cleanup confirmed.";
                } else summary = "Codex execution or the approval callback failed.";
            } finally {
                // Success and cancellation become observable only after all observed owned processes exit.
                if (rpc != null && !rpc.stop()) {
                    if (wasInterrupted) Thread.currentThread().interrupt();
                    throw new RuntimeCleanupException("Codex process cleanup could not be confirmed; workspace execution must remain blocked.");
                }
                removeProcessState();
            }
            try {
                if (observerFailure != null) throw observerFailure;
                if (diff != null && !observerFailed) {
                    Text retained = retain(diff, Math.min(256 * 1024, options.maxOutputChars()));
                    emit(EventType.ARTIFACT, new EventPayload.Artifact("codex-turn.diff", "text/x-diff", retained.value,
                            diffTruncated || retained.truncated, "codex:thread=" + threadId + ";turn=" + turnId));
                }
                if (outputTruncated) summary += " Retained output was truncated to the configured limit.";
                run = run.transitionTo(result, now());
                emit(EventType.RUN_FINISHED, new EventPayload.RunFinished(result, summary));
                return run;
            } finally {
                if (wasInterrupted) Thread.currentThread().interrupt();
            }
        }

        private void startProcess() throws IOException {
            synchronized (processGate) {
                checkCanceled();
                processState = Files.createTempDirectory("execvori-codex-");
                List<String> command = owner.command("app-server", "--stdio");
                command.addAll(IsolationPolicy.startupArguments());
                command.add("-c"); command.add("sqlite_home=" + JsonRpcProcess.JSON.writeValueAsString(processState.toString()));
                command.add("-c"); command.add("log_dir=" + JsonRpcProcess.JSON.writeValueAsString(processState.toString()));
                ProcessBuilder builder = new ProcessBuilder(command).directory(workspace.toFile());
                // CODEX_HOME and all auth/provider/managed policy settings remain untouched.
                CodexRuntime.prepareCliEnvironment(builder);
                rpc = new JsonRpcProcess(builder.start());
            }
        }

        private void closeProcess() {
            localCancel.cancel();
            synchronized (processGate) { if (rpc != null) rpc.stop(); }
        }

        private JsonNode call(String method, ObjectNode params) {
            long id = ++requestSequence;
            rpc.send(object().put("id", id).put("method", method).set("params", params));
            for (;;) {
                checkCanceled(); checkDeadline();
                JsonNode message = receive();
                if (message == null) continue;
                if (message.has("id") && !message.has("method")) {
                    if (!message.path("id").isIntegralNumber() || message.path("id").asLong() != id) {
                        throw new ProtocolException("Codex responded with an unexpected request identity");
                    }
                    if (message.has("error")) throw new ProtocolException("Codex rejected " + method + "; configuration or protocol requirements were not met.");
                    if (!message.path("result").isObject()) throw new ProtocolException("Codex returned a malformed response");
                    return message.path("result");
                }
                if (turnId == null) {
                    if (message.has("id")) { rejectUnknown(message); throw new ProtocolException("Codex requested an action before a turn was established"); }
                    if (earlyNotifications.size() >= 128) throw new ProtocolException("Codex startup notification queue exceeded its limit");
                    earlyNotifications.add(message);
                } else handle(message);
            }
        }

        private JsonNode receive() {
            try { return rpc.poll(50); }
            catch (InterruptedException interrupted) {
                wasInterrupted = true;
                throw new Canceled();
            }
        }

        private void flushNotifications() {
            while (!earlyNotifications.isEmpty()) handle(earlyNotifications.remove());
        }

        private void handle(JsonNode message) {
            if (!message.path("method").isTextual()) throw new ProtocolException("Codex sent an unexpected protocol response");
            String method = message.path("method").asText();
            JsonNode params = message.path("params");
            if (!params.isObject() && !params.isNull() && !params.isMissingNode()) throw new ProtocolException("Codex sent malformed notification parameters");
            if (message.has("id")) { handleApproval(message, method, params); return; }
            if ("thread/started".equals(method)) {
                if (threadId == null || !threadId.equals(params.path("thread").path("id").asText())) {
                    throw new ProtocolException("Codex started an unexpected thread");
                }
                return;
            }
            if (method.startsWith("turn/") || method.startsWith("item/") || "error".equals(method)) {
                correlate(params);
            } else {
                // Informational account, model, config and thread-status notifications carry no task result.
                if (params.has("threadId") && !Objects.equals(threadId, params.path("threadId").asText())) {
                    throw new ProtocolException("Codex notification belongs to another thread");
                }
                return;
            }
            switch (method) {
                case "turn/started" -> {
                    if (!turnId.equals(params.path("turn").path("id").asText()) || sawTurnStart) {
                        throw new ProtocolException("Codex started an unexpected or duplicate turn");
                    }
                    sawTurnStart = true;
                }
                case "turn/completed" -> {
                    if (!turnId.equals(params.path("turn").path("id").asText()) || turnOutcome != null) {
                        throw new ProtocolException("Codex completed an unexpected or duplicate turn");
                    }
                    turnOutcome = params.path("turn").path("status").asText();
                    if (!Set.of("completed", "interrupted", "failed").contains(turnOutcome)) {
                        throw new ProtocolException("Codex completion was not terminal");
                    }
                }
                case "item/started", "item/completed" -> item(params.path("item"), method.endsWith("completed"));
                case "item/agentMessage/delta" -> {
                    requireItem(params, "agentMessage");
                    if (!params.path("delta").isTextual()) throw new ProtocolException("Codex text delta is not text");
                    Text text = retain(params.path("delta").asText(), options.maxOutputChars());
                    if (!text.value.isEmpty()) emit(EventType.TEXT_DELTA, new EventPayload.TextDelta(text.value));
                }
                case "item/commandExecution/outputDelta" -> requireItem(params, "commandExecution");
                case "item/fileChange/outputDelta" -> requireItem(params, "fileChange");
                case "turn/diff/updated" -> {
                    if (!params.path("diff").isTextual()) throw new ProtocolException("Codex diff is not text");
                    String value = params.path("diff").asText();
                    int limit = Math.min(256 * 1024, options.maxOutputChars());
                    diffTruncated = value.length() > limit;
                    diff = value.substring(0, Math.min(value.length(), limit));
                }
                case "error" -> {
                    if (!params.path("willRetry").isBoolean()) throw new ProtocolException("Codex error has no retry disposition");
                    if (!params.path("willRetry").asBoolean()) throw new ProtocolException("Codex reported a non-retryable provider error.");
                }
                default -> { /* Correlated optional progress notifications do not imply completion. */ }
            }
        }

        private void correlate(JsonNode params) {
            if (threadId == null || turnId == null || !threadId.equals(params.path("threadId").asText())) {
                throw new ProtocolException("Codex event does not belong to the active thread");
            }
            String eventTurn = params.path("turnId").asText(null);
            if (eventTurn == null) eventTurn = params.path("turn").path("id").asText(null);
            if (!turnId.equals(eventTurn)) throw new ProtocolException("Codex event does not belong to the active turn");
            if (turnOutcome != null) throw new ProtocolException("Codex emitted task events after turn completion");
        }

        private void item(JsonNode item, boolean completed) {
            String id = identifier(item.path("id"), "item");
            String type = identifier(item.path("type"), "item type");
            if (!Set.of("userMessage", "agentMessage", "reasoning", "plan", "commandExecution", "fileChange", "contextCompaction").contains(type)) {
                throw new ProtocolException("Codex attempted an unsupported tool or integration");
            }
            if (completed) {
                JsonNode started = items.get(id);
                if (started == null || !type.equals(started.path("type").asText()) || !completedItems.add(id)) {
                    throw new ProtocolException("Codex completed an unknown or duplicate item");
                }
                Integer proposalSize = proposalSizes.remove(id);
                if (proposalSize != null) cachedProposalChars -= proposalSize;
                items.put(id, object().put("id", id).put("type", type));
            } else {
                if (items.size() >= 4096 || items.containsKey(id)) {
                    throw new ProtocolException("Codex item identities exceeded their limit or were reused");
                }
                ObjectNode retained = object().put("id", id).put("type", type);
                if ("fileChange".equals(type) && fileChangesAllowed(item)) {
                    String proposal = approvalDescription(item);
                    if (proposal != null) {
                        if (cachedProposalChars + proposal.length() > 1024 * 1024) {
                            throw new ProtocolException("Codex pending proposals exceeded the bounded cache");
                        }
                        retained.set("changes", item.path("changes").deepCopy());
                        cachedProposalChars += proposal.length();
                        proposalSizes.put(id, proposal.length());
                    }
                }
                items.put(id, retained);
            }
            if ("commandExecution".equals(type)) {
                if (!IsolationPolicy.contains(workspace, item.path("cwd").asText())) {
                    throw new ProtocolException("Codex command was outside the granted workspace");
                }
                Text detail = retain(item.path("command").asText(), 4096);
                Text output = retain(utf8Prefix(item.path("aggregatedOutput").asText(""), 65536), 65536);
                boolean truncated = detail.truncated || output.truncated
                        || item.path("aggregatedOutput").asText("").getBytes(StandardCharsets.UTF_8).length > 65536;
                JsonNode exit = item.path("exitCode");
                emit(EventType.TOOL_UPDATED, new EventPayload.ToolUpdated(id, "command", boundedIdentifier(item.path("status").asText("unknown")),
                        detail.value, output.value, exit.isInt() ? exit.intValue() : null, truncated));
            } else if ("fileChange".equals(type)) {
                boolean inWorkspace = fileChangesAllowed(item);
                if (!inWorkspace && completed && "completed".equals(item.path("status").asText())) {
                    throw new ProtocolException("Codex reported file changes outside the granted workspace");
                }
                Text detail = retain("File changes: " + item.path("changes").size(), 4096);
                emit(EventType.TOOL_UPDATED, new EventPayload.ToolUpdated(id, "fileChange",
                        boundedIdentifier(item.path("status").asText("unknown")), detail.value, "", null, detail.truncated));
            }
        }

        private void requireItem(JsonNode params, String type) {
            String id = identifier(params.path("itemId"), "item");
            JsonNode item = items.get(id);
            if (item == null || !type.equals(item.path("type").asText()) || completedItems.contains(id)) {
                throw new ProtocolException("Codex output references an unknown or completed item");
            }
        }

        private void handleApproval(JsonNode message, String method, JsonNode params) {
            JsonNode id = message.path("id");
            if ((!id.isTextual() && !id.isIntegralNumber()) || id.toString().length() > 256) {
                throw new ProtocolException("Codex approval has an invalid request identity");
            }
            correlate(params);
            String key = id.toString(); // Retains string-versus-number identity on the response wire.
            if (approvalResponses.size() >= 4096 || approvalResponses.containsKey(key)) {
                throw new ProtocolException("Codex approval identities exceeded their limit or were reused");
            }
            String decision = "decline";
            switch (method) {
                case "item/commandExecution/requestApproval" -> {
                    // on-request can authorize arbitrary sandbox escalation; no enforceable ceiling is supplied.
                }
                case "item/fileChange/requestApproval" -> {
                    JsonNode proposed = items.get(params.path("itemId").asText());
                    boolean permitted = proposed != null && "fileChange".equals(proposed.path("type").asText())
                            && !completedItems.contains(params.path("itemId").asText())
                            && (!params.has("grantRoot") || params.path("grantRoot").isNull())
                            && fileChangesAllowed(proposed);
                    if (permitted) {
                        String description = approvalDescription(proposed);
                        if (description == null) break;
                        boolean accepted = approvals.approve(new RuntimeApproval(key, "file-change", description),
                                () -> canceled() || System.nanoTime() >= deadline);
                        checkCanceled();
                        checkDeadline();
                        if (accepted && fileChangesAllowed(proposed)) decision = "accept";
                    }
                }
                case "item/permissions/requestApproval" -> {
                    ObjectNode denied = object(); denied.putObject("permissions"); denied.put("scope", "turn");
                    respond(id, denied); approvalResponses.put(key, "permissions-denied"); return;
                }
                default -> {
                    rejectUnknown(message);
                    throw new ProtocolException("Codex requested an unsupported client capability; request rejected.");
                }
            }
            approvalResponses.put(key, decision);
            respond(id, object().put("decision", decision));
        }

        private boolean fileChangesAllowed(JsonNode item) {
            JsonNode changes = item.path("changes");
            if (!changes.isArray() || changes.isEmpty()) return false;
            for (JsonNode change : changes) {
                if (!IsolationPolicy.contains(workspace, change.path("path").asText())) return false;
                String kind = change.path("kind").path("type").asText();
                if (!Set.of("add", "delete", "update").contains(kind)) return false;
                JsonNode move = change.path("kind").path("move_path");
                if (!move.isMissingNode() && !move.isNull() && !IsolationPolicy.contains(workspace, move.asText())) return false;
            }
            return true;
        }

        private String approvalDescription(JsonNode item) {
            StringBuilder description = new StringBuilder("Apply this Codex file change once inside ").append(workspace).append(":\n");
            for (JsonNode change : item.path("changes")) {
                description.append(change.path("path").asText()).append(" (").append(change.path("kind").path("type").asText()).append(")\n");
                JsonNode move = change.path("kind").path("move_path");
                if (move.isTextual()) description.append("Move to: ").append(move.asText()).append('\n');
                if (!change.path("diff").isTextual()) return null;
                description.append(change.path("diff").asText()).append('\n');
                // An approval must show the entire supplied patch; decline proposals too large to review here.
                if (description.length() > 16384) return null;
            }
            return description.toString();
        }

        private void respond(JsonNode id, ObjectNode result) {
            ObjectNode response = object(); response.set("id", id); response.set("result", result); rpc.send(response);
        }

        private void rejectUnknown(JsonNode message) {
            ObjectNode response = object(); response.set("id", message.path("id"));
            response.putObject("error").put("code", -32601).put("message", "Execvori does not support this provider request");
            rpc.send(response);
        }

        private void notify(String method, ObjectNode params) {
            ObjectNode notification = object().put("method", method);
            if (params != null) notification.set("params", params);
            rpc.send(notification);
        }

        private void interruptTurn() {
            if (rpc == null || threadId == null || turnId == null) return;
            try {
                rpc.send(object().put("id", ++requestSequence).put("method", "turn/interrupt")
                        .set("params", object().put("threadId", threadId).put("turnId", turnId)));
            } catch (ProtocolException ignored) { }
            // Process cleanup in finally confirms cancellation even if the provider never acknowledges.
        }

        private boolean canceled() {
            return closed.get() || localCancel.isCancellationRequested() || callerCancellation.isCancellationRequested()
                    || Thread.currentThread().isInterrupted();
        }

        private void checkCanceled() {
            if (Thread.interrupted()) { wasInterrupted = true; throw new Canceled(); }
            if (canceled()) throw new Canceled();
        }

        private void checkDeadline() {
            if (System.nanoTime() >= deadline) throw new ProtocolException("Codex exceeded the configured execution deadline.");
        }

        private void emit(EventType type, EventPayload payload) {
            if (++sequence > 100000) throw new ProtocolException("Codex event count exceeded the adapter limit");
            try { observer.accept(new RuntimeEvent(UUID.randomUUID(), run.id(), sequence, now(), CodexRuntime.ID, 1, type, payload)); }
            catch (RuntimeException failure) { observerFailed = true; throw new ObserverFailure(failure); }
        }

        private Instant now() {
            Instant current = Instant.now();
            if (current.isAfter(timestamp)) timestamp = current;
            return timestamp;
        }

        private Text retain(String value, int limit) {
            int length = Math.min(value.length(), Math.min(limit, outputRemaining));
            if (length > 0 && length < value.length() && Character.isHighSurrogate(value.charAt(length - 1))) length--;
            boolean truncated = length != value.length();
            outputTruncated |= truncated;
            outputRemaining -= length;
            return new Text(value.substring(0, length), truncated);
        }

        private void removeProcessState() {
            if (processState == null) return;
            try (var paths = Files.walk(processState)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            } catch (IOException ignored) {
                // Provider-owned temporary diagnostics are never returned; do not delete outside this owned directory.
            }
        }
    }

    private static ObjectNode object() { return JsonRpcProcess.JSON.createObjectNode(); }

    private static String identifier(JsonNode value, String field) {
        if (!value.isTextual() || value.asText().isBlank() || value.asText().length() > 256) {
            throw new ProtocolException("Codex returned an invalid " + field + " identity");
        }
        return value.asText();
    }

    private static String boundedIdentifier(String value) { return value.substring(0, Math.min(value.length(), 256)); }

    private static String utf8Prefix(String value, int maximumBytes) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maximumBytes) return value;
        int end = maximumBytes;
        while (end > 0 && (bytes[end] & 0xc0) == 0x80) end--;
        return new String(bytes, 0, end, StandardCharsets.UTF_8);
    }

    private record Text(String value, boolean truncated) { }
    private static final class Canceled extends RuntimeException { }
    private static final class ObserverFailure extends RuntimeException {
        private final RuntimeException original;
        ObserverFailure(RuntimeException original) { super(original); this.original = original; }
    }
}
