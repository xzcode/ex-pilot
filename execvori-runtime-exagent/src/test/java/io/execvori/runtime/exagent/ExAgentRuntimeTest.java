package io.execvori.runtime.exagent;

import static org.junit.jupiter.api.Assertions.*;
import static io.execvori.runtime.exagent.ExAgentHttp.JSON;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.execvori.domain.Project;
import io.execvori.domain.RunState;
import io.execvori.runtime.spi.*;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(15)
class ExAgentRuntimeTest {
    private static final String TOKEN = "fixture-service-token-01234567890123456789";
    private static final String FINGERPRINT = "a".repeat(64);
    @TempDir Path workspace;

    @Test void realHttpCarriesExactApprovalAndDurableIntentBeforeSubmission() throws Exception {
        var journal = new Journal();
        try (var fixture = new Fixture("success", journal); var runtime = new ExAgentRuntime(fixture.options(), () -> TOKEN);
             var session = runtime.openSession(project())) {
            List<RuntimeEvent> events = new ArrayList<>();
            var result = session.execute(request(), events::add, () -> false, (approval, stop) -> {
                assertFalse(Files.exists(workspace.resolve("result.md")));
                assertEquals(FINGERPRINT, approval.providerRequestId());
                assertEquals("file_write", approval.toolName());
                assertTrue(approval.description().contains("result.md"));
                assertFalse(approval.localRead());
                return true;
            }, journal);
            assertEquals(RunState.SUCCEEDED, result.state());
            assertEquals("approved\n", Files.readString(workspace.resolve("result.md")));
            assertEquals(List.of("save", "begin", "complete"), journal.history);
            assertEquals(1, fixture.submissions.get());
            assertEquals(1, fixture.approvals.get());
            assertEquals(1, events.stream().filter(e -> e.type() == EventType.TEXT_DELTA).count());
            var usage = events.stream().map(RuntimeEvent::payload).filter(EventPayload.ModelUsage.class::isInstance)
                    .map(EventPayload.ModelUsage.class::cast).toList();
            assertEquals(1, usage.size(), "streaming cumulative usage must not double count");
            assertEquals(5, usage.getFirst().totalTokens());
            assertEquals(EventType.RUN_FINISHED, events.getLast().type());
            assertTrue(journal.finalCheckpoint.content().contains("\"cleanup_confirmed\":true"));
            assertFalse(journal.finalCheckpoint.content().contains(TOKEN));
            assertNull(fixture.failure);
        }
    }

    @Test void denialReachesServiceWithoutExecutingTheTool() throws Exception {
        var journal = new Journal();
        try (var fixture = new Fixture("success", journal); var runtime = new ExAgentRuntime(fixture.options(), () -> TOKEN);
             var session = runtime.openSession(project())) {
            var result = session.execute(request(), ignored -> { }, () -> false, (approval, stop) -> false, journal);
            assertEquals(RunState.CANCELED, result.state());
            assertEquals(1, fixture.denials.get());
            assertFalse(Files.exists(workspace.resolve("result.md")));
            assertTrue(journal.history.contains("complete"));
        }
    }

    @Test void unavailableServiceBeforeSubmissionDoesNotCreateAnUncertainIntent() throws Exception {
        var journal = new Journal();
        try (var fixture = new Fixture("health-unavailable", journal); var runtime = new ExAgentRuntime(fixture.options(), () -> TOKEN);
             var session = runtime.openSession(project())) {
            assertThrows(IllegalStateException.class,
                    () -> session.execute(request(), ignored -> { }, () -> false, (approval, stop) -> true, journal));
            assertTrue(journal.history.isEmpty());
            assertEquals(0, fixture.submissions.get());
        }
    }

    @Test void lostStartAcknowledgementIsNotRetriedAndLeavesIntentUnresolved() throws Exception {
        var journal = new Journal();
        try (var fixture = new Fixture("lost", journal); var runtime = new ExAgentRuntime(fixture.options(), () -> TOKEN);
             var session = runtime.openSession(project())) {
            var failure = assertThrows(RuntimeCleanupException.class,
                    () -> session.execute(request(), ignored -> { }, () -> false, (approval, stop) -> true, journal));
            assertFalse(failure.getMessage().contains(TOKEN));
            assertEquals(1, fixture.submissions.get());
            assertEquals(List.of("save", "begin"), journal.history);
        }
    }

    @Test void cancellationWaitsForActualCleanupInsteadOfAcceptingTheCancelReceipt() throws Exception {
        var journal = new Journal();
        try (var fixture = new Fixture("cancel", journal); var runtime = new ExAgentRuntime(fixture.options(), () -> TOKEN);
             var session = runtime.openSession(project())) {
            List<RuntimeEvent> events = new ArrayList<>();
            var result = session.execute(request(), events::add, fixture.cancelRequested::get, (approval, stop) -> false, journal);
            assertEquals(RunState.CANCELED, result.state());
            assertEquals(1, fixture.cancellations.get());
            assertTrue(fixture.statusReads.get() >= 3);
            assertEquals(1, events.stream().filter(e -> e.type() == EventType.RUN_FINISHED).count());
            assertEquals(List.of("save", "begin", "complete"), journal.history);
        }
    }

    @Test void approvalDrainsUsageThatWasCommittedAfterTheInitialEventPage() throws Exception {
        var journal = new Journal();
        try (var fixture = new Fixture("late-usage", journal); var runtime = new ExAgentRuntime(fixture.options(), () -> TOKEN);
             var session = runtime.openSession(project())) {
            List<RuntimeEvent> events = new ArrayList<>();
            AtomicBoolean canceled = new AtomicBoolean();
            var result = session.execute(request(), events::add, canceled::get, (approval, stop) -> {
                assertEquals(1, events.stream().filter(e -> e.type() == EventType.MODEL_USAGE).count(),
                        "The preceding usage must commit before the controller blocks in approval");
                canceled.set(true);
                return false;
            }, journal);
            assertEquals(RunState.CANCELED, result.state());
            assertEquals(1, fixture.cancellations.get());
            assertFalse(Files.exists(workspace.resolve("result.md")));
        }
    }

    @Test void unknownOrUnconfirmedCleanupNeverProducesTerminalSuccess() throws Exception {
        for (String mode : List.of("unknown", "unclean", "wrong-report")) {
            var journal = new Journal();
            try (var fixture = new Fixture(mode, journal); var runtime = new ExAgentRuntime(fixture.options(), () -> TOKEN);
                 var session = runtime.openSession(project())) {
                List<RuntimeEvent> events = new ArrayList<>();
                assertThrows(RuntimeCleanupException.class,
                        () -> session.execute(request(), events::add, () -> false, (approval, stop) -> true, journal));
                assertFalse(journal.history.contains("complete"));
                assertTrue(events.stream().noneMatch(e -> e.type() == EventType.RUN_FINISHED));
                assertEquals(1, fixture.submissions.get());
            }
        }
    }

    @Test void invalidEventCursorOrScopeCannotBeApproved() throws Exception {
        for (String mode : List.of("gap", "wrong-version", "wrong-receipt", "wrong-workspace", "oversize")) {
            var journal = new Journal();
            try (var fixture = new Fixture(mode, journal); var runtime = new ExAgentRuntime(fixture.options(), () -> TOKEN);
                 var session = runtime.openSession(project())) {
                assertThrows(RuntimeCleanupException.class,
                        () -> session.execute(request(), ignored -> { }, () -> false, (approval, stop) -> fail("Invalid action must not reach approval"), journal));
                assertEquals(0, fixture.approvals.get());
                assertFalse(journal.history.contains("complete"));
            }
        }
    }

    @Test void redirectsAndAmbiguousJsonAreRefusedWithoutReplayingTheMutation() throws Exception {
        for (String mode : List.of("redirect", "duplicate-json")) {
            var journal = new Journal();
            try (var fixture = new Fixture(mode, journal); var runtime = new ExAgentRuntime(fixture.options(), () -> TOKEN);
                 var session = runtime.openSession(project())) {
                assertThrows(RuntimeCleanupException.class,
                        () -> session.execute(request(), ignored -> { }, () -> false, (approval, stop) -> false, journal));
                assertEquals(1, fixture.submissions.get());
                assertEquals(0, fixture.redirected.get());
            }
        }
    }

    @Test void authorityIsHostConfiguredAndDisabledByDefault() {
        assertFalse(ExAgentOptions.disabled().enabled());
        for (String uri : List.of("http://localhost:7871/", "http://example.com/", "https://127.0.0.1/a", "http://user:pass@127.0.0.1/", "http://127.0.0.1/?token=x"))
            assertThrows(IllegalArgumentException.class, () -> options(URI.create(uri)));
        try (var runtime = new ExAgentRuntime(ExAgentOptions.disabled(), () -> TOKEN)) {
            assertFalse(runtime.availability().available());
            assertFalse(runtime.descriptor().capabilities().contains(RuntimeCapability.RESUME));
            assertFalse(runtime.descriptor().capabilities().contains(RuntimeCapability.IMAGE_INPUT));
            assertThrows(IllegalStateException.class, () -> runtime.openSession(project()));
        }
    }

    private SessionRequest project() { return new SessionRequest(new Project(UUID.randomUUID(), "fixture", workspace, Instant.now())); }
    private RunRequest request() { return new RunRequest(UUID.randomUUID(), "Write the reviewed fixture file"); }
    private ExAgentOptions options(URI endpoint) {
        return new ExAgentOptions(true, endpoint, "EX_AGENT_SERVICE_TOKEN", "fixture", "coding",
                Duration.ofSeconds(2), Duration.ofSeconds(5), 4096, 2048);
    }

    private static final class Journal implements RuntimeJournal {
        final List<String> history = new ArrayList<>();
        RuntimeCheckpoint finalCheckpoint;
        @Override public void save(RuntimeCheckpoint checkpoint) { history.add("save"); }
        @Override public void begin(String id, String kind, String description) { assertEquals(List.of("save"), history); history.add("begin"); }
        @Override public void complete(String id, RuntimeCheckpoint checkpoint) { history.add("complete"); finalCheckpoint = checkpoint; }
        @Override public void finish(String id, RuntimeCheckpoint checkpoint, EventPayload.RunFinished result) { history.add("complete"); finalCheckpoint = checkpoint; }
    }

    private final class Fixture implements AutoCloseable {
        final HttpServer server;
        final String mode;
        final Journal journal;
        final AtomicInteger submissions = new AtomicInteger(), approvals = new AtomicInteger(), denials = new AtomicInteger(),
                cancellations = new AtomicInteger(), statusReads = new AtomicInteger(), redirected = new AtomicInteger();
        final AtomicBoolean cancelRequested = new AtomicBoolean();
        volatile Throwable failure;
        String id, requestId;
        Fixture(String mode, Journal journal) throws IOException {
            this.mode = mode; this.journal = journal;
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", this::serve); server.start();
        }
        ExAgentOptions options() { return ExAgentRuntimeTest.this.options(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/")); }
        private void serve(HttpExchange exchange) throws IOException {
            try {
                assertEquals("Bearer " + TOKEN, exchange.getRequestHeaders().getFirst("Authorization"));
                String path = exchange.getRequestURI().getPath();
                if (path.equals("/v1/health")) {
                    if (mode.equals("health-unavailable")) { exchange.sendResponseHeaders(503, -1); exchange.close(); }
                    else send(exchange, JSON.createObjectNode().put("api_version", 1));
                    return;
                }
                assertTrue(journal.history.contains("begin"), "Durable intent must precede any service session action");
                if (path.equals("/v1/sessions")) {
                    JsonNode body = JSON.readTree(exchange.getRequestBody());
                    id = body.path("id").asText(); assertEquals(workspace.toRealPath().toString(), body.path("workspace").asText());
                    send(exchange, JSON.createObjectNode().put("id", id)); return;
                }
                if (path.endsWith("/runs")) {
                    submissions.incrementAndGet();
                    requestId = JSON.readTree(exchange.getRequestBody()).path("request_id").asText();
                    if (mode.equals("lost")) { exchange.close(); return; }
                    if (mode.equals("redirect")) {
                        exchange.getResponseHeaders().set("Location", options().endpoint().resolve("evil").toString());
                        exchange.sendResponseHeaders(307, -1); exchange.close(); return;
                    }
                    if (mode.equals("duplicate-json")) { sendRaw(exchange, "{\"request_id\":\"a\",\"request_id\":\"b\"}"); return; }
                    if (mode.equals("cancel")) cancelRequested.set(true);
                    send(exchange, JSON.createObjectNode().put("session_id", mode.equals("wrong-receipt") ? "another-session" : id).put("request_id", requestId)); return;
                }
                if (path.equals("/evil")) { redirected.incrementAndGet(); send(exchange, JSON.createObjectNode()); return; }
                if (path.endsWith("/approve") || path.endsWith("/deny")) {
                    JsonNode body = JSON.readTree(exchange.getRequestBody());
                    assertEquals(requestId, body.path("request_id").asText()); assertEquals(FINGERPRINT, body.path("fingerprint").asText());
                    if (path.endsWith("/approve")) { approvals.incrementAndGet(); Files.writeString(workspace.resolve("result.md"), "approved\n"); }
                    else denials.incrementAndGet();
                    send(exchange, JSON.createObjectNode()); return;
                }
                if (path.endsWith("/cancel")) { cancellations.incrementAndGet(); send(exchange, JSON.createObjectNode()); return; }
                if (path.endsWith("/events")) {
                    if (mode.equals("oversize")) { sendRaw(exchange, "{\"data\":\"" + "a".repeat(5000) + "\"}"); return; }
                    long after = Long.parseLong(exchange.getRequestURI().getQuery().split("&")[0].split("=")[1]);
                    ArrayNode all = JSON.createArrayNode();
                    all.add(event(mode.equals("gap") ? 2 : 1, JSON.createObjectNode().put("kind", "run_started")));
                    if (mode.equals("late-usage") && statusReads.get() > 0)
                        all.add(event(2, JSON.createObjectNode().put("kind", "model_turn_received").set("turn", JSON.createObjectNode().set("usage", usage()))));
                    if (approvals.get() > 0) {
                        all.add(event(2, JSON.createObjectNode().put("kind", "tool_started").put("call_id", "write").put("name", "file_write")));
                        all.add(event(3, JSON.createObjectNode().put("kind", "tool_finished").set("result", JSON.createObjectNode().put("call_id", "write").put("name", "file_write").put("is_error", false).set("output", JSON.createObjectNode().put("path", "result.md")))));
                        all.add(event(4, JSON.createObjectNode().put("kind", "model").set("event", JSON.createObjectNode().put("kind", "text_delta").put("text", "Saved result.md"))));
                        all.add(event(5, JSON.createObjectNode().put("kind", "model").set("event", JSON.createObjectNode().put("kind", "usage_updated").set("usage", usage()))));
                        all.add(event(6, JSON.createObjectNode().put("kind", "model_turn_received").set("turn", JSON.createObjectNode().set("usage", usage()))));
                    }
                    ArrayNode page = JSON.createArrayNode(); all.forEach(e -> { if (e.path("sequence").asLong() > after) page.add(e); });
                    send(exchange, JSON.createObjectNode().put("next_cursor", all.get(all.size() - 1).path("sequence").asLong()).put("has_more", false).set("events", page)); return;
                }
                if (path.equals("/v1/sessions/" + id)) {
                    int reads = statusReads.incrementAndGet();
                    String state = mode.equals("unknown") ? "unknown" : mode.equals("unclean") || mode.equals("wrong-report") ? "completed"
                            : mode.equals("late-usage") && cancellations.get() > 0 ? "cancelled"
                            : mode.equals("cancel") ? reads >= 3 && cancellations.get() > 0 ? "cancelled" : "running"
                            : approvals.get() > 0 ? "completed" : denials.get() > 0 ? "cancelled" : "waiting_approval";
                    ObjectNode status = JSON.createObjectNode().put("id", id).put("request_id", requestId).put("state", state)
                            .put("cleanup_confirmed", !mode.equals("unclean") && !state.equals("running") && !state.equals("unknown"));
                    if (state.equals("waiting_approval")) status.set("pending", JSON.createObjectNode().put("fingerprint", FINGERPRINT).put("tool_name", "file_write")
                            .put("environment_id", "fixture").put("workspace", mode.equals("wrong-workspace") ? "/wrong" : workspace.toRealPath().toString())
                            .set("arguments", JSON.createObjectNode().put("path", "result.md").put("content", "approved\n")));
                    else status.set("report", JSON.createObjectNode().put("session_id", id).put("run_id", 1)
                            .put("status", mode.equals("wrong-report") ? "cancelled" : state).put("reason", "Fixture " + state).putNull("final_answer"));
                    send(exchange, status); return;
                }
                throw new AssertionError("Unexpected route " + path);
            } catch (Throwable error) {
                failure = error;
                try { exchange.sendResponseHeaders(500, -1); exchange.close(); } catch (IOException ignored) { }
            }
        }
        private ObjectNode usage() { return JSON.createObjectNode().put("source", "reported").put("input_tokens", 3).put("output_tokens", 2).put("total_tokens", 5); }
        private JsonNode event(long sequence, JsonNode event) { return JSON.createObjectNode().put("version", mode.equals("wrong-version") ? 1 : 2).put("session_id", id).put("run_id", 1).put("sequence", sequence).set("event", event); }
        private void send(HttpExchange exchange, JsonNode value) throws IOException { sendRaw(exchange, value.toString()); }
        private void sendRaw(HttpExchange exchange, String value) throws IOException {
            byte[] body = value.getBytes(StandardCharsets.UTF_8); exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length); exchange.getResponseBody().write(body); exchange.close();
        }
        @Override public void close() { server.stop(0); }
    }
}
