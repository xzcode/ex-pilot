package io.execvori.runtime.exagent;

import static io.execvori.runtime.exagent.ExAgentHttp.JSON;
import static io.execvori.runtime.exagent.ExAgentHttp.uncertain;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.runtime.spi.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * EX Agent API v1 adapter. Pilot owns user approval and its durable guard; the Rust service
 * owns the Agent loop, exact action validation, execution isolation and its own durable journal.
 * A lost acknowledgement never becomes a second submission or permission to release the guard.
 */
public final class ExAgentRuntime implements AgentRuntime {
    public static final String ID = "ex-agent-api";
    private static final RuntimeDescriptor DESCRIPTOR = new RuntimeDescriptor(ID, "EX Agent", "1.0.0",
            Set.of(RuntimeCapability.STREAMING_TEXT, RuntimeCapability.CANCELLATION,
                    RuntimeCapability.APPROVALS, RuntimeCapability.TOOL_EVENTS,
                    RuntimeCapability.WORKSPACE_EXECUTION, RuntimeCapability.DURABLE_OPERATIONS));
    private final ExAgentOptions options;
    private final Supplier<String> credentials;
    private final ExAgentHttp http;
    private final Set<ApiSession> sessions = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean closed = new AtomicBoolean();

    public ExAgentRuntime(ExAgentOptions options) {
        this(options, () -> System.getenv(options.tokenEnvironment()));
    }

    /** Credential resolution is a trusted embedding hook, never a model-supplied value. */
    public ExAgentRuntime(ExAgentOptions options, Supplier<String> credentials) {
        this.options = Objects.requireNonNull(options);
        this.credentials = Objects.requireNonNull(credentials);
        http = new ExAgentHttp(options);
    }

    @Override public RuntimeDescriptor descriptor() { return DESCRIPTOR; }

    @Override public RuntimeAvailability availability() {
        if (!options.enabled() || closed.get())
            return new RuntimeAvailability(ID, false, DESCRIPTOR.version(), "EX Agent API is disabled by the operator");
        boolean configured;
        try { configured = validToken(credentials.get()); } catch (RuntimeException ignored) { configured = false; }
        return new RuntimeAvailability(ID, configured, DESCRIPTOR.version(), configured
                ? "EX Agent API configured; the service independently validates the exact workspace and profile when a task starts"
                : "EX Agent API requires the configured private service credential");
    }

    @Override public void validatePrompt(SessionRequest request, String prompt) {
        if (prompt == null || prompt.isBlank() || prompt.getBytes(StandardCharsets.UTF_8).length > 262144)
            throw new IllegalArgumentException("EX Agent prompt must contain 1–262144 UTF-8 bytes");
    }

    @Override public RuntimeSession openSession(SessionRequest request) {
        if (!options.enabled() || closed.get()) throw new IllegalStateException("EX Agent API is disabled or closed");
        String token = credentials.get();
        if (!validToken(token)) throw new IllegalStateException("EX Agent API credential is unavailable or invalid");
        Path workspace;
        try { workspace = request.project().workspace().toRealPath(); }
        catch (IOException failure) { throw new IllegalArgumentException("EX Agent requires an existing authorized workspace"); }
        var session = new ApiSession(new Session(UUID.randomUUID(), request.project().id(), ID, Instant.now()), workspace, token);
        sessions.add(session);
        if (closed.get()) { session.close(); throw new IllegalStateException("EX Agent API is closing"); }
        return session;
    }

    @Override public void close() {
        if (closed.compareAndSet(false, true)) sessions.forEach(ApiSession::close);
        stopTransportWhenUnused();
    }

    private void stopTransportWhenUnused() { if (closed.get() && sessions.isEmpty()) http.shutdown(); }

    private static boolean validToken(String token) {
        return token != null && token.length() >= 32 && token.length() <= 8192
                && token.chars().allMatch(c -> c >= 33 && c <= 126);
    }

    private final class ApiSession implements RuntimeSession {
        private final Session metadata;
        private final Path workspace;
        private final String token;
        private final AtomicBoolean canceled = new AtomicBoolean();
        private final AtomicBoolean sessionClosed = new AtomicBoolean();
        private final AtomicBoolean executing = new AtomicBoolean();
        private final AtomicBoolean used = new AtomicBoolean();
        private long cursor;
        private long outputSequence;
        private long engineRun;
        private long reportedTotal;
        private int reportedTurns;
        private boolean sawText;
        private boolean sawUnknown;
        private final Set<String> decided = new HashSet<>();

        ApiSession(Session metadata, Path workspace, String token) {
            this.metadata = metadata; this.workspace = workspace; this.token = token;
        }
        @Override public Session session() { return metadata; }

        @Override public Run execute(RunRequest request, Consumer<RuntimeEvent> observer, CancellationToken cancellation) {
            return execute(request, observer, cancellation, (approval, stop) -> false, RuntimeJournal.TRANSIENT);
        }
        @Override public Run execute(RunRequest request, Consumer<RuntimeEvent> observer,
                                     CancellationToken cancellation, ApprovalHandler approvals) {
            return execute(request, observer, cancellation, approvals, RuntimeJournal.TRANSIENT);
        }

        @Override public Run execute(RunRequest request, Consumer<RuntimeEvent> observer,
                                     CancellationToken cancellation, ApprovalHandler approvals, RuntimeJournal journal) {
            Objects.requireNonNull(observer); Objects.requireNonNull(cancellation);
            Objects.requireNonNull(approvals); Objects.requireNonNull(journal);
            if (sessionClosed.get() || !used.compareAndSet(false, true) || !executing.compareAndSet(false, true))
                throw new IllegalStateException("An EX Agent runtime session can execute one attempt");
            String serviceSession = "pilot-" + request.runId();
            String path = "v1/sessions/" + serviceSession;
            String operation = "exagent:" + request.runId();
            Instant started = Instant.now();
            long deadline = System.nanoTime() + options.runTimeout().toNanos();
            boolean intentStarted = false;
            try {
                if (stopped(cancellation)) return finish(request, observer, RunState.CANCELED, "Canceled before EX Agent submission", started);
                validatePrompt(null, request.prompt());
                JsonNode health;
                try { health = http.request("GET", "v1/health", null, token); }
                catch (RuntimeCleanupException unavailable) {
                    throw new IllegalStateException("EX Agent API is unavailable before submission; no service task was started");
                }
                if (number(health, "api_version") != 1) throw new IllegalArgumentException("Unsupported EX Agent API version");
                if (stopped(cancellation)) return finish(request, observer, RunState.CANCELED, "Canceled before EX Agent submission", started);
                // This complete scope is saved before even the remote session creation. Never replay after uncertainty.
                ObjectNode scope = object("session_id", serviceSession).put("request_id", request.runId().toString())
                        .put("endpoint", options.endpoint().toString()).put("workspace", workspace.toString())
                        .put("profile", options.profile()).put("connection", options.connection());
                journal.save(new RuntimeCheckpoint("ex-agent-api-v1", scope.toString(), "EX Agent request identity before submission"));
                journal.begin(operation, "exagent", "Submit EX Agent session " + serviceSession + " in reviewed workspace " + bounded(workspace.toString(), 1400));
                intentStarted = true;
                JsonNode created = http.request("POST", "v1/sessions", object("id", serviceSession)
                        .put("workspace", workspace.toString()).put("profile", options.profile()).put("connection", options.connection()), token);
                same(created, "id", serviceSession);
                JsonNode accepted = http.request("POST", path + "/runs", object("request_id", request.runId().toString())
                        .put("prompt", request.prompt()), token);
                same(accepted, "session_id", serviceSession);
                same(accepted, "request_id", request.runId().toString());
                boolean cancelSent = false;
                long cleanupDeadline = 0;
                while (true) {
                    if (Thread.currentThread().isInterrupted()) throw uncertain("EX Agent supervision was interrupted");
                    boolean shouldCancel = stopped(cancellation) || System.nanoTime() >= deadline;
                    if (shouldCancel && !cancelSent) {
                        http.request("POST", path + "/cancel", object("request_id", request.runId().toString()), token);
                        cancelSent = true;
                        cleanupDeadline = System.nanoTime() + options.requestTimeout().multipliedBy(2).toNanos();
                    }
                    drain(path, serviceSession, request, observer);
                    JsonNode current = http.request("GET", path, null, token);
                    same(current, "id", serviceSession);
                    same(current, "request_id", request.runId().toString());
                    String state = text(current, "state");
                    if (state.equals("unknown") || sawUnknown) throw uncertain("EX Agent reports an unknown execution outcome; inspect its retained session before reconciling Pilot");
                    if (Set.of("completed", "failed", "cancelled").contains(state)) {
                        if (!bool(current, "cleanup_confirmed")) throw uncertain("EX Agent finished without confirmed execution cleanup");
                        // Terminal status follows the durable events; drain again to include events committed after the first GET.
                        drain(path, serviceSession, request, observer);
                        if (sawUnknown) throw uncertain("EX Agent contains unknown tool evidence despite its terminal status");
                        JsonNode report = current.get("report");
                        if (report == null || !report.isObject()) throw uncertain("EX Agent completion has no run report");
                        same(report, "session_id", serviceSession);
                        String reportStatus = text(report, "status");
                        if ((state.equals("completed") && !reportStatus.equals("completed"))
                                || (state.equals("cancelled") && !reportStatus.equals("cancelled"))
                                || (state.equals("failed") && !Set.of("failed", "refused", "stopped").contains(reportStatus)))
                            throw uncertain("EX Agent completion status disagrees with its report");
                        long runNumber = number(report, "run_id");
                        if (runNumber < 1 || (engineRun != 0 && engineRun != runNumber)) throw uncertain("EX Agent report belongs to another run");
                        String answer = optionalText(report, "final_answer");
                        if (!sawText && answer != null && !answer.isEmpty()) emit(request, observer, new EventPayload.TextDelta(bounded(answer, options.maxOutputChars())));
                        RunState result = state.equals("completed") ? RunState.SUCCEEDED : state.equals("cancelled") ? RunState.CANCELED : RunState.FAILED;
                        String summary = optionalText(report, "reason");
                        summary = summary == null || summary.isBlank() ? "EX Agent " + state : bounded(summary, 1024);
                        scope.put("state", state).put("engine_run_id", runNumber).put("event_cursor", cursor).put("cleanup_confirmed", true);
                        journal.finish(operation, new RuntimeCheckpoint("ex-agent-api-v1", scope.toString(), "EX Agent execution and cleanup confirmed"),
                                new EventPayload.RunFinished(result, summary));
                        return finish(request, observer, result, summary, started);
                    }
                    if (state.equals("waiting_approval") && !cancelSent) {
                        // Status can advance after the first event page. Commit every preceding model
                        // event before Pilot enters WAITING_APPROVAL (including when the user cancels there).
                        drain(path, serviceSession, request, observer);
                        if (sawUnknown) throw uncertain("EX Agent approval contains an earlier unknown tool outcome");
                        JsonNode pending = current.get("pending");
                        if (pending == null || !pending.isObject()) throw uncertain("EX Agent approval is missing its exact action");
                        String fingerprint = text(pending, "fingerprint");
                        if (!fingerprint.matches("[a-f0-9]{64}")) throw uncertain("EX Agent approval has an invalid fingerprint");
                        same(pending, "workspace", workspace.toString());
                        String tool = text(pending, "tool_name");
                        if (!tool.matches("[A-Za-z0-9_.-]{1,128}") || text(pending, "environment_id").isBlank()
                                || !pending.path("arguments").isObject()) throw uncertain("EX Agent approval scope is invalid");
                        if (decided.add(fingerprint)) {
                            String description = "Session: " + serviceSession + "\n" + pending.toPrettyString();
                            boolean approved = description.length() <= 64000 && approvals.approve(new RuntimeApproval(
                                    fingerprint, "EX Agent tool action", description, tool, workspace.toString(), false),
                                    () -> stopped(cancellation) || System.nanoTime() >= deadline);
                            if (!stopped(cancellation) && System.nanoTime() < deadline)
                                http.request("POST", path + (approved ? "/approve" : "/deny"), object("request_id", request.runId().toString())
                                        .put("fingerprint", fingerprint), token);
                        }
                    } else if (!state.equals("running") && !state.equals("waiting_approval")) {
                        throw uncertain("EX Agent returned an unsupported execution state");
                    }
                    if (cancelSent && System.nanoTime() >= cleanupDeadline) throw uncertain("EX Agent cancellation was requested but cleanup was not confirmed");
                    Thread.sleep(75);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw uncertain("EX Agent supervision was interrupted; cleanup remains unconfirmed");
            } catch (RuntimePauseException | RuntimeCleanupException known) {
                throw known;
            } catch (RuntimeException failure) {
                if (intentStarted) throw uncertain("EX Agent supervision failed after durable submission intent ("
                        + failure.getClass().getSimpleName() + "); inspect the retained service session");
                throw failure;
            } finally {
                executing.set(false);
                if (sessionClosed.get()) sessions.remove(this);
                stopTransportWhenUnused();
            }
        }

        private void drain(String path, String serviceSession, RunRequest request, Consumer<RuntimeEvent> observer) {
            for (int page = 0; page < 100; page++) {
                JsonNode response = http.request("GET", path + "/events?after=" + cursor + "&limit=100", null, token);
                JsonNode events = response.get("events");
                if (events == null || !events.isArray() || events.size() > 100) throw uncertain("EX Agent event page exceeds its contract");
                for (JsonNode event : events) {
                    same(event, "session_id", serviceSession);
                    // API v1 carries the existing core RuntimeEvent v2 wire format.
                    if (number(event, "version") != 2 || number(event, "sequence") != cursor + 1)
                        throw uncertain("EX Agent durable event sequence is missing or incompatible");
                    long run = number(event, "run_id");
                    if (run < 1 || (engineRun != 0 && engineRun != run)) throw uncertain("EX Agent event belongs to another run");
                    engineRun = run;
                    translate(event.get("event"), request, observer);
                    cursor++;
                }
                if (number(response, "next_cursor") != cursor) throw uncertain("EX Agent event cursor does not match its evidence");
                if (!bool(response, "has_more")) return;
                if (events.isEmpty()) throw uncertain("EX Agent event pagination made no progress");
            }
            throw uncertain("EX Agent event backlog exceeds the bounded supervision window");
        }

        private void translate(JsonNode event, RunRequest request, Consumer<RuntimeEvent> observer) {
            String kind = text(event, "kind");
            if (kind.equals("tool_unknown")) { sawUnknown = true; return; }
            if (kind.equals("model")) {
                JsonNode model = event.get("event");
                if ("text_delta".equals(text(model, "kind"))) {
                    String delta = text(model, "text");
                    if (delta.length() > options.maxOutputChars()) throw uncertain("EX Agent text event exceeds its display bound");
                    sawText = true;
                    emit(request, observer, new EventPayload.TextDelta(delta));
                }
            } else if (kind.equals("model_turn_received")) {
                JsonNode usage = event.path("turn").path("usage");
                // Streaming usage updates may be cumulative. Only one complete reported turn is an increment.
                if ("reported".equals(optionalText(usage, "source")) && nonnegative(usage.get("input_tokens")) && nonnegative(usage.get("output_tokens"))) {
                    long input = usage.get("input_tokens").longValue(), output = usage.get("output_tokens").longValue();
                    long total = Math.addExact(input, output);
                    if (nonnegative(usage.get("total_tokens")) && usage.get("total_tokens").longValue() != total) return;
                    reportedTotal = Math.addExact(reportedTotal, total);
                    emit(request, observer, new EventPayload.ModelUsage(++reportedTurns, input, output, total, reportedTotal));
                }
            } else if (kind.equals("tool_started")) {
                emit(request, observer, new EventPayload.ToolUpdated(text(event, "call_id"), text(event, "name"), "running",
                        "EX Agent execution started", "", null, false));
            } else if (kind.equals("tool_finished")) {
                JsonNode result = event.get("result");
                String output = result.path("output").toString();
                Integer exit = result.path("output").path("exit_code").canConvertToInt() ? result.path("output").path("exit_code").intValue() : null;
                emit(request, observer, new EventPayload.ToolUpdated(text(result, "call_id"), text(result, "name"),
                        bool(result, "is_error") ? "failed" : "completed", "EX Agent recorded tool outcome",
                        bounded(output, options.maxOutputChars()), exit, output.length() > options.maxOutputChars()));
            }
        }

        private void emit(RunRequest request, Consumer<RuntimeEvent> observer, EventPayload payload) {
            long sequence = ++outputSequence;
            EventType type = payload instanceof EventPayload.TextDelta ? EventType.TEXT_DELTA
                    : payload instanceof EventPayload.ToolUpdated ? EventType.TOOL_UPDATED
                    : payload instanceof EventPayload.ModelUsage ? EventType.MODEL_USAGE : EventType.RUN_FINISHED;
            UUID id = UUID.nameUUIDFromBytes((request.runId() + ":ex-agent:" + sequence).getBytes(StandardCharsets.UTF_8));
            observer.accept(new RuntimeEvent(id, request.runId(), sequence, Instant.now(), ID, 1, type, payload));
        }

        private Run finish(RunRequest request, Consumer<RuntimeEvent> observer, RunState state, String summary, Instant started) {
            emit(request, observer, new EventPayload.RunFinished(state, summary));
            return new Run(request.runId(), metadata.id(), state, started, Instant.now());
        }
        private boolean stopped(CancellationToken token) { return canceled.get() || closed.get() || sessionClosed.get() || token.isCancellationRequested(); }
        @Override public void cancel() { canceled.set(true); }
        @Override public void close() {
            sessionClosed.set(true); cancel();
            if (!executing.get()) sessions.remove(this);
            stopTransportWhenUnused();
        }
    }

    private static ObjectNode object(String key, String value) { return JSON.createObjectNode().put(key, value); }
    private static String bounded(String value, int max) { return value.length() <= max ? value : value.substring(0, max); }
    private static String text(JsonNode object, String field) {
        String value = optionalText(object, field);
        if (value == null) throw uncertain("EX Agent response is missing a required text field");
        return value;
    }
    private static String optionalText(JsonNode object, String field) {
        JsonNode value = object == null ? null : object.get(field);
        return value != null && value.isTextual() ? value.textValue() : null;
    }
    private static void same(JsonNode object, String field, String expected) {
        if (!expected.equals(text(object, field))) throw uncertain("EX Agent response identity or workspace does not match the submitted scope");
    }
    private static long number(JsonNode object, String field) {
        JsonNode value = object == null ? null : object.get(field);
        if (!nonnegative(value)) throw uncertain("EX Agent response contains an invalid numeric field");
        return value.longValue();
    }
    private static boolean nonnegative(JsonNode value) { return value != null && value.isIntegralNumber() && value.canConvertToLong() && value.longValue() >= 0; }
    private static boolean bool(JsonNode object, String field) {
        JsonNode value = object == null ? null : object.get(field);
        if (value == null || !value.isBoolean()) throw uncertain("EX Agent response contains an invalid boolean field");
        return value.booleanValue();
    }
}
