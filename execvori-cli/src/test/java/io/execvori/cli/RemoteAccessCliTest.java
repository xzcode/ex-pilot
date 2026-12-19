package io.execvori.cli;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

class RemoteAccessCliTest {
    @Test
    void invitationsRequireAnExplicitRoleScopeAndBoundedLifetimeBeforeSending() throws Exception {
        List<Request> requests = new CopyOnWriteArrayList<>();
        HttpServer server = server(requests);
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            String project = UUID.randomUUID().toString();
            for (String[] invalid : List.of(
                    new String[] {"--name", "Phone", "--projects", project},
                    new String[] {"--name", "Phone", "--role", "admin", "--projects", project},
                    new String[] {"--name", "Phone", "--role", "viewer", "--projects", project, "--allow-task-creation"},
                    new String[] {"--name", "Phone", "--role", "viewer", "--projects", "*"},
                    new String[] {"--name", "Phone", "--role", "viewer", "--projects", project + ","},
                    new String[] {"--name", "Phone", "--role", "viewer", "--projects", project + "," + project},
                    new String[] {"--name", "Phone", "--role", "viewer", "--projects", project, "--ttl-seconds", "29"},
                    new String[] {"--name", "Phone", "--role", "viewer", "--projects", project, "--session-seconds", "604801"})) {
                String[] arguments = new String[invalid.length + 2];
                arguments[0] = "access"; arguments[1] = "invite";
                System.arraycopy(invalid, 0, arguments, 2, invalid.length);
                assertEquals(2, execute(base, arguments));
            }
            assertTrue(requests.isEmpty());
            String second = UUID.randomUUID().toString();
            assertEquals(0, execute(base, "access", "invite", "--name", "手机", "--role", "operator",
                    "--projects", project + "," + second));
            Request created = requests.getFirst();
            assertEquals("POST", created.method());
            assertEquals("/api/v1/access/invitations", created.path());
            assertTrue(created.body().contains("\"projectIds\":[\"" + project + "\",\"" + second + "\"]"));
            assertTrue(created.body().contains("\"role\":\"OPERATOR\""));
            assertTrue(created.body().contains("\"sessionSeconds\":86400"));
            assertTrue(created.body().contains("手机"));
            assertFalse(created.body().contains("allowTaskCreation"), "Existing invitations must not acquire the new capability");
            assertEquals(0, execute(base, "access", "invite", "--name", "Task phone", "--role", "operator",
                    "--projects", project, "--allow-task-creation"));
            assertTrue(requests.getLast().body().contains("\"allowTaskCreation\":true"));
        } finally { server.stop(0); }
    }

    @Test
    void deviceAndInvitationRevocationStayOnLocalAdministrationRoutes() throws Exception {
        List<Request> requests = new CopyOnWriteArrayList<>();
        HttpServer server = server(requests);
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            String id = UUID.randomUUID().toString();
            assertEquals(0, execute(base, "access", "revoke", id));
            assertEquals(0, execute(base, "access", "revoke-invitation", id));
            assertEquals(0, execute(base, "access", "audit", "--limit", "20", "--offset", "0"));
            assertEquals("/api/v1/access/devices/" + id + "/revoke", requests.get(0).path());
            assertEquals("/api/v1/access/invitations/" + id + "/revoke", requests.get(1).path());
            assertTrue(requests.get(2).path().startsWith("/api/v1/access/audit?"));
            assertEquals("GET", requests.get(2).method());
            assertEquals(2, execute("https://example.invalid", "access", "devices"));
            assertEquals(3, requests.size());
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

    private static int execute(String base, String... arguments) {
        String[] args = new String[arguments.length + 2];
        args[0] = "--server"; args[1] = base;
        System.arraycopy(arguments, 0, args, 2, arguments.length);
        return new ExecvoriCli().run(args, new PrintWriter(new StringWriter()), new PrintWriter(new StringWriter()));
    }

    private record Request(String method, String path, String body) { }
}
