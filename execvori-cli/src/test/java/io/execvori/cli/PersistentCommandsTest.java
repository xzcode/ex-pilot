package io.execvori.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class PersistentCommandsTest {
    @Test
    void runtimeContextUsesReadOnlyScopedEndpointAndRejectsQueryInjection() throws Exception {
        String project = UUID.randomUUID().toString();
        List<String> requests = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/projects/" + project + "/runtime-context", exchange -> {
            requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
            byte[] response = "{\"supported\":true,\"mcpServers\":[]}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            assertEquals(2, execute("--server", base, "projects", "context").status());
            assertEquals(2, execute("--server", base, "projects", "context", project, "--runtime", "native-api&other=true").status());
            assertTrue(requests.isEmpty());
            Result result = execute("--server", base, "projects", "context", project);
            assertEquals(0, result.status());
            assertTrue(result.stdout().contains("mcpServers"));
            assertEquals(0, execute("--server", base, "projects", "context", project, "--runtime", "stub").status());
            assertEquals(List.of("GET /api/v1/projects/" + project + "/runtime-context?runtimeId=native-api",
                    "GET /api/v1/projects/" + project + "/runtime-context?runtimeId=stub"), requests);
        } finally { server.stop(0); }
    }

    @Test
    void checkpointResumeRequiresReviewAndPreservesExplicitIdempotencyKey() throws Exception {
        String run = UUID.randomUUID().toString();
        String session = UUID.randomUUID().toString();
        List<String> requests = new CopyOnWriteArrayList<>();
        List<String> keys = new CopyOnWriteArrayList<>();
        List<String> bodies = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/runs", exchange -> {
            requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath());
            keys.add(String.valueOf(exchange.getRequestHeaders().getFirst("Idempotency-Key")));
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = "{\"recoverable\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            assertEquals(2, execute("--server", base, "runs", "resume", run).status());
            assertEquals(2, execute("--server", base, "runs", "resume", run,
                    "--confirm-workspace-reviewed", "false").status());
            assertEquals(2, execute("--server", base, "runs", "resume", run,
                    "--confirm-workspace-reviewed", "--confirm-workspace-reviewed").status());
            assertEquals(2, execute("--server", base, "runs", "retry", run,
                    "--idempotency-key", "invalid key").status());
            assertEquals(2, execute("--server", base, "runs", "retry", run,
                    "--idempotency-key", "x\r\nheader:value").status());
            assertTrue(requests.isEmpty(), "Invalid resume or key syntax must not create an attempt");
            assertEquals(0, execute("--server", base, "runs", "checkpoint", run).status());
            assertEquals(0, execute("--server", base, "runs", "pause", run).status());
            for (int index = 0; index < 2; index++) {
                assertEquals(0, execute("--server", base, "runs", "resume", run,
                        "--confirm-workspace-reviewed", "--idempotency-key", "resume:browser-1").status());
            }
            assertEquals(0, execute("--server", base, "runs", "retry", run,
                    "--idempotency-key", "fresh-retry-1").status());
            assertEquals(0, execute("--server", base, "runs", "start", "--session", session,
                    "--prompt", "one task", "--idempotency-key", "submit-1").status());
            assertEquals(List.of("GET /api/v1/runs/" + run + "/checkpoint", "POST /api/v1/runs/" + run + "/pause",
                    "POST /api/v1/runs/" + run + "/resume", "POST /api/v1/runs/" + run + "/resume",
                    "POST /api/v1/runs/" + run + "/retry", "POST /api/v1/runs"), requests);
            assertEquals(List.of("null", "null", "resume:browser-1", "resume:browser-1", "fresh-retry-1", "submit-1"), keys);
            assertEquals("{\"confirmWorkspaceReviewed\":true}", bodies.get(2));
            assertEquals(bodies.get(2), bodies.get(3));
            assertTrue(bodies.get(5).contains("\"sessionId\":\"" + session + "\""));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void resumeConflictIsReturnedWithoutAutomaticReplay() throws Exception {
        String run = UUID.randomUUID().toString();
        List<String> requests = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/runs/" + run + "/resume", exchange -> {
            requests.add(exchange.getRequestMethod());
            byte[] response = "{\"message\":\"Operation outcome is uncertain; recovery is blocked\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(409, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            Result result = execute("--server", "http://127.0.0.1:" + server.getAddress().getPort(), "runs", "resume", run,
                    "--confirm-workspace-reviewed", "--idempotency-key", "resume-conflict");
            assertEquals(1, result.status());
            assertTrue(result.stderr().contains("HTTP 409"));
            assertTrue(result.stderr().contains("uncertain"));
            assertTrue(result.stdout().isEmpty());
            assertEquals(List.of("POST"), requests);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void workspaceGuardReconciliationRequiresExplicitFlagBeforeSendingRequest() throws Exception {
        String project = UUID.randomUUID().toString();
        String run = UUID.randomUUID().toString();
        String guard = "/api/v1/projects/" + project + "/execution-guard";
        List<String> requests = new CopyOnWriteArrayList<>();
        AtomicReference<String> reconcileBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(guard, exchange -> {
            requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath());
            reconcileBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = ("GET".equals(exchange.getRequestMethod()) ? "null" : "{\"runId\":\"" + run + "\"}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            assertEquals(2, execute("--server", base, "projects", "reconcile", project, "--run", run).status());
            assertEquals(2, execute("--server", base, "projects", "reconcile", project,
                    "--run", run, "--confirm-stopped", "false").status());
            assertEquals(2, execute("--server", base, "projects", "reconcile", project,
                    "--run", run, "--confirm-stopped", "--confirm-stopped").status());
            assertEquals(2, execute("--server", base, "projects", "reconcile", project, "--confirm-stopped").status());
            assertTrue(requests.isEmpty(), "Usage errors must not clear a server guard");
            Result queried = execute("--server", base, "projects", "guard", project);
            assertEquals(0, queried.status());
            assertEquals("null", queried.stdout().strip());
            assertEquals(0, execute("--server", base, "projects", "reconcile", project,
                    "--run", run, "--confirm-stopped").status());
            assertTrue(reconcileBody.get().contains("\"runId\":\"" + run + "\""));
            assertTrue(reconcileBody.get().contains("\"confirmedStopped\":true"));
            assertEquals(0, execute("--server", base, "projects", "reconcile", project,
                    "--confirm-stopped", "--run", run).status());
            assertEquals(List.of("GET " + guard, "POST " + guard + "/reconcile", "POST " + guard + "/reconcile"), requests);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void runtimeStatusAndWorkspaceAuthorizationUseServerRoutes() throws Exception {
        String project = UUID.randomUUID().toString();
        List<String> requests = new CopyOnWriteArrayList<>();
        AtomicReference<String> grantBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1", exchange -> {
            String path = exchange.getRequestURI().getPath();
            requests.add(exchange.getRequestMethod() + " " + path);
            String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if ("POST".equals(exchange.getRequestMethod()) && path.endsWith("/execution-authorization")) {
                grantBody.set(request);
            }
            String text = path.equals("/api/v1/runtimes/status") ? "[{\"id\":\"codex\",\"available\":false}]"
                    : "{\"authorized\":false}";
            byte[] response = text.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            Result status = execute("--server", base, "runtimes", "status");
            assertEquals(0, status.status());
            assertTrue(status.stdout().contains("\"available\":false"));
            assertEquals(0, execute("--server", base, "projects", "authorization", project).status());
            assertEquals(0, execute("--server", base, "projects", "authorize", project, "--workspace", "/workspace/example").status());
            assertTrue(grantBody.get().contains("\"authorized\":true"));
            assertTrue(grantBody.get().contains("\"workspace\":\"/workspace/example\""));
            assertEquals(0, execute("--server", base, "projects", "revoke", project).status());
            assertEquals(List.of("GET /api/v1/runtimes/status",
                    "GET /api/v1/projects/" + project + "/execution-authorization",
                    "POST /api/v1/projects/" + project + "/execution-authorization",
                    "POST /api/v1/projects/" + project + "/execution-authorization/revoke"), requests);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void artifactCommandPreservesUtf8ContentWithoutAddingNewline() throws Exception {
        String run = UUID.randomUUID().toString();
        String artifact = UUID.randomUUID().toString();
        String text = "diff fixture — 中文\nlast line without newline";
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/runs/" + run + "/artifacts/" + artifact + "/content", exchange -> {
            assertTrue(exchange.getRequestHeaders().getFirst("Accept").contains("text/plain"));
            byte[] response = text.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/plain;charset=UTF-8");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            Result result = execute("--server", "http://127.0.0.1:" + server.getAddress().getPort(),
                    "runs", "artifact", run, artifact);
            assertEquals(0, result.status());
            assertEquals(text, result.stdout());
            assertTrue(result.stderr().isEmpty());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void persistentCommandSendsEscapedJsonAndPrintsServerResponse() throws Exception {
        AtomicReference<String> received = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/projects", exchange -> {
            assertEquals("POST", exchange.getRequestMethod());
            assertEquals("application/json", exchange.getRequestHeaders().getFirst("Content-Type"));
            received.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = "{\"id\":\"fixture\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            Result result = execute("--server", "http://127.0.0.1:" + server.getAddress().getPort(),
                    "projects", "create", "--name", "Quoted \"name\"\n中文", "--workspace", "C:\\workspace\\fixture");
            assertEquals(0, result.status());
            assertEquals("{\"id\":\"fixture\"}", result.stdout().strip());
            assertTrue(received.get().contains("\"name\":\"Quoted \\\"name\\\"\\n中文\""));
            assertTrue(received.get().contains("C:\\\\workspace\\\\fixture"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void httpConflictFailsWithoutPretendingSuccess() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/runs", exchange -> {
            byte[] response = "{\"code\":\"CONFLICT\",\"message\":\"Run is terminal\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(409, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            Result result = execute("--server", "http://127.0.0.1:" + server.getAddress().getPort(),
                    "runs", "cancel", UUID.randomUUID().toString());
            assertEquals(1, result.status());
            assertTrue(result.stdout().isEmpty());
            assertTrue(result.stderr().contains("HTTP 409"));
            assertTrue(result.stderr().contains("CONFLICT"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void unsafeServerUrlsAndInvalidOptionsFailBeforeMakingRequests() {
        for (String url : new String[] {"https://localhost:7820", "http://example.com:7820",
                "http://user:secret@localhost:7820", "http://localhost:7820/path"}) {
            Result result = execute("--server", url, "projects", "list");
            assertEquals(2, result.status());
            assertTrue(!result.stderr().contains("secret"));
        }
        assertEquals(2, execute("runs", "show", "bad-id").status());
        assertEquals(2, execute("projects", "list", "--limit", "0").status());
        assertEquals(2, execute("sessions", "create", "--project").status());
    }

    @Test
    void watchPrintsSseAndReturnsWhenTerminalStreamCloses() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String runId = UUID.randomUUID().toString();
        server.createContext("/api/v1/runs/" + runId + "/events/stream", exchange -> {
            assertEquals("after=2", exchange.getRequestURI().getQuery());
            byte[] response = "id:3\nevent:RUN_FINISHED\ndata:{\"type\":\"RUN_FINISHED\"}\n\n".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            Result result = execute("--server", "http://127.0.0.1:" + server.getAddress().getPort(),
                    "runs", "watch", runId, "--after", "2");
            assertEquals(0, result.status());
            assertTrue(result.stdout().contains("id:3"));
            assertTrue(result.stdout().contains("RUN_FINISHED"));
        } finally {
            server.stop(0);
        }
    }

    private static Result execute(String... args) {
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        int status = new ExecvoriCli().run(args, new PrintWriter(out), new PrintWriter(err));
        return new Result(status, out.toString(), err.toString());
    }

    private record Result(int status, String stdout, String stderr) {}
}
