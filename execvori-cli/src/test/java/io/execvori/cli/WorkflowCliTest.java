package io.execvori.cli;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkflowCliTest {
    @TempDir Path directory;

    @Test
    void fileSubmissionIsBoundedUtf8AndRetainsExactBytesAndIdempotency() throws Exception {
        List<String> bodies = new CopyOnWriteArrayList<>();
        List<String> keys = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/workflows", exchange -> {
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            keys.add(String.valueOf(exchange.getRequestHeaders().getFirst("Idempotency-Key")));
            byte[] response = "{\"state\":\"RUNNING\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            Path plan = directory.resolve("workflow.json");
            String content = "{\n  \"name\": \"任务组\",\n  \"nodes\": []\n}\n";
            Files.writeString(plan, content, StandardCharsets.UTF_8);
            assertEquals(2, execute(base, "workflows", "create", "--file", plan.toString()).status());
            assertEquals(2, execute(base, "workflows", "create", "--file", plan.toString(),
                    "--idempotency-key", "bad key").status());
            Path large = directory.resolve("oversized.json");
            Files.write(large, new byte[65_537]);
            assertEquals(2, execute(base, "workflows", "create", "--file", large.toString(),
                    "--idempotency-key", "workflow-one").status());
            Path invalid = directory.resolve("invalid.json");
            Files.write(invalid, new byte[]{(byte) 0xc0, (byte) 0x80});
            assertEquals(2, execute(base, "workflows", "create", "--file", invalid.toString(),
                    "--idempotency-key", "workflow-one").status());
            assertTrue(bodies.isEmpty(), "Invalid submissions must fail before contacting the server");
            for (int i = 0; i < 2; i++) {
                assertEquals(0, execute(base, "workflows", "create", "--file", plan.toString(),
                        "--idempotency-key", "workflow-one").status());
            }
            assertEquals(List.of(content, content), bodies);
            assertEquals(List.of("workflow-one", "workflow-one"), keys);
        } finally { server.stop(0); }
    }

    @Test
    void reportIsReadOnlyAndPreservesOriginalUtf8WithoutAddedNewline() throws Exception {
        String id = UUID.randomUUID().toString();
        String content = "# 任务组验收\nCaptured evidence; no automatic merge.";
        List<String> methods = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/workflows/" + id + "/evidence/content", exchange -> {
            methods.add(exchange.getRequestMethod());
            byte[] response = content.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/plain;charset=UTF-8");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            Result result = execute("http://127.0.0.1:" + server.getAddress().getPort(), "workflows", "report", id);
            assertEquals(0, result.status());
            assertEquals(content, result.output());
            assertEquals(List.of("GET"), methods);
        } finally { server.stop(0); }
    }

    private static Result execute(String server, String... arguments) {
        String[] args = new String[arguments.length + 2];
        args[0] = "--server";
        args[1] = server;
        System.arraycopy(arguments, 0, args, 2, arguments.length);
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        int status = new ExecvoriCli().run(args, new PrintWriter(out), new PrintWriter(err));
        return new Result(status, out.toString(), err.toString());
    }

    private record Result(int status, String output, String error) {}
}
