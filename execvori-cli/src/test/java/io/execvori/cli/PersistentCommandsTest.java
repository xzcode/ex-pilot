package io.execvori.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class PersistentCommandsTest {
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
