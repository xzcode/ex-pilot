package io.execvori.cli;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

class RemoteWorkerCliTest {
    @Test
    void recoveryRequiresExplicitRemoteStopConfirmationBeforeAnyRequest() throws Exception {
        List<Request> requests = new CopyOnWriteArrayList<>();
        HttpServer server = server(requests);
        try {
            String base = base(server), lease = UUID.randomUUID().toString();
            assertEquals(2, execute(base, "workers", "reconcile", lease).status());
            assertEquals(2, execute(base, "workers", "reconcile", lease, "--confirm-stopped", "false").status());
            assertEquals(2, execute(base, "workers", "reconcile", lease, "--confirm-stopped", "--confirm-stopped").status());
            assertTrue(requests.isEmpty());
            assertEquals(0, execute(base, "workers", "reconcile", lease, "--confirm-stopped").status());
            assertEquals(List.of(new Request("POST", "/api/v1/worker-leases/" + lease + "/reconcile", "{\"confirmedStopped\":true}")), requests);
        } finally { server.stop(0); }
    }

    @Test
    void bindingUsesOnlyWorkerAliasesAndEnrollmentLimitsAreCheckedBeforeSending() throws Exception {
        List<Request> requests = new CopyOnWriteArrayList<>();
        HttpServer server = server(requests);
        try {
            String base = base(server), worker = UUID.randomUUID().toString(), project = UUID.randomUUID().toString();
            List<String> bind = new ArrayList<>(List.of("workers", "bind", "--project", project, "--worker", worker, "--workspace", "/tmp/project", "--runtime", "native-api"));
            assertEquals(2, execute(base, bind.toArray(String[]::new)).status());
            bind.set(7, "../outside");
            assertEquals(2, execute(base, bind.toArray(String[]::new)).status());
            bind.set(7, "approved-workspace");
            bind.set(9, "shell");
            assertEquals(2, execute(base, bind.toArray(String[]::new)).status());
            assertEquals(2, execute(base, "workers", "enroll", "--name", "worker", "--ttl-seconds", "29").status());
            assertEquals(2, execute(base, "workers", "enroll", "--name", "worker", "--ttl-seconds", "3601").status());
            assertTrue(requests.isEmpty());
            bind.set(9, "native-api");
            assertEquals(0, execute(base, bind.toArray(String[]::new)).status());
            Request binding = requests.getFirst();
            assertEquals("POST", binding.method());
            assertEquals("/api/v1/projects/" + project + "/remote-binding", binding.path());
            assertTrue(binding.body().contains("\"workspaceId\":\"approved-workspace\""));
            assertTrue(binding.body().contains("\"workerId\":\"" + worker + "\""));
            assertEquals(0, execute(base, "workers", "enroll", "--name", "测试 Worker", "--ttl-seconds", "600").status());
            assertTrue(requests.get(1).body().contains("\"ttlSeconds\":600"));
            assertTrue(requests.get(1).body().contains("测试 Worker"));
            assertEquals(0, execute(base, "workers", "lease", worker).status());
            assertEquals("GET", requests.get(2).method());
        } finally { server.stop(0); }
    }

    private static HttpServer server(List<Request> requests) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/", exchange -> {
            requests.add(new Request(exchange.getRequestMethod(), exchange.getRequestURI().toString(),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            byte[] response = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        return server;
    }
    private static String base(HttpServer server) { return "http://127.0.0.1:" + server.getAddress().getPort(); }
    private static Result execute(String server, String... arguments) {
        String[] args = new String[arguments.length + 2];
        args[0] = "--server"; args[1] = server;
        System.arraycopy(arguments, 0, args, 2, arguments.length);
        StringWriter out = new StringWriter(), err = new StringWriter();
        int status = new ExecvoriCli().run(args, new PrintWriter(out), new PrintWriter(err));
        return new Result(status, out.toString(), err.toString());
    }
    private record Request(String method, String path, String body) {}
    private record Result(int status, String output, String error) {}
}
