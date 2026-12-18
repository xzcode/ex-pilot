package io.execvori.server;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.execvori.control.ExecutionService;
import io.execvori.control.access.RemoteAccessProtocol.Role;
import io.execvori.control.access.RemoteAccessService;
import io.execvori.domain.RunState;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.stub.StubRuntime;
import io.execvori.storage.SqliteExecutionStore;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RemoteAccessGatewayTest {
    @TempDir static Path temp;
    private static Path password;
    private static Path identity;
    private static SSLContext tls;

    @BeforeAll static void createDisposableTrustedTlsIdentity() throws Exception {
        password = privateFile(temp.resolve("password.txt"), "human-access-tls-fixture\n");
        identity = temp.resolve("human.p12");
        Path keytool = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("win") ? "keytool.exe" : "keytool");
        assertTrue(Files.isRegularFile(keytool));
        Path output = temp.resolve("keytool.log");
        Process process = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", "human-gateway",
                "-keyalg", "RSA", "-keysize", "2048", "-validity", "2", "-dname", "CN=localhost",
                "-ext", "SAN=ip:127.0.0.1,dns:localhost", "-storetype", "PKCS12", "-keystore", identity.toString(),
                "-storepass:file", password.toString(), "-noprompt").redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue(), "The disposable TLS identity must be generated successfully");
        } finally {
            if (process.isAlive()) { process.destroyForcibly(); process.waitFor(5, TimeUnit.SECONDS); }
        }
        ownerOnly(identity);
        KeyStore trust = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(identity)) { trust.load(input, "human-access-tls-fixture".toCharArray()); }
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(trust);
        tls = SSLContext.getInstance("TLS");
        tls.init(null, factory.getTrustManagers(), null);
    }

    @Test void configurationIsHttpsOnlyAndRequiresOneCanonicalReviewedOrigin() {
        assertFalse(RemoteAccessProperties.disabled().enabled());
        for (String origin : List.of("http://example.com", "https://example.com/", "https://example.com:443",
                "https://user@example.com", "https://example.com?token=x", "https://example.com#x",
                "https://Example.com", "https://example.com:0", "https://example.com:99999")) {
            assertThrows(IllegalArgumentException.class, () -> new RemoteAccessProperties(true,
                    "127.0.0.1", 7840, origin, identity.toString(), password.toString()));
        }
        assertThrows(IllegalArgumentException.class, () -> new RemoteAccessProperties(true,
                "127.0.0.1", 7840, "https://example.com", "", ""));
        assertThrows(IllegalArgumentException.class, () -> new RemoteAccessProperties(true,
                "localhost", 7840, "https://example.com", identity.toString(), password.toString()));
        assertDoesNotThrow(() -> new RemoteAccessProperties(true, "::1", 7840,
                "https://[::1]:7840", identity.toString(), password.toString()));
    }

    @Test void actualTlsPairsOneUseCookieAndReadsOnlyExplicitProjects() throws Exception {
        try (Fixture f = new Fixture(); HttpClient untrusted = HttpClient.newHttpClient()) {
            assertThrows(IOException.class, () -> untrusted.send(f.request("GET", "/api/v1/access/session", null, null, null).build(),
                    HttpResponse.BodyHandlers.ofString()));
            assertTrue(f.gateway.status().tls());
            assertTrue(f.gateway.status().certificateSha256().matches("[a-f0-9]{64}"));
            var anonymous = f.get("/api/v1/access/session", null);
            assertEquals(200, anonymous.statusCode());
            assertFalse(json(anonymous).path("authenticated").asBoolean());
            assertEquals(401, f.get("/api/v1/projects", null).statusCode());

            var invitation = f.access.createInvitation("Phone", Role.VIEWER, List.of(f.project), 300, 3600);
            var paired = f.post("/api/v1/access/pair", Map.of("token", invitation.token()), null, null);
            assertEquals(200, paired.statusCode(), paired.body());
            String cookieHeader = paired.headers().firstValue("Set-Cookie").orElseThrow();
            assertTrue(cookieHeader.startsWith(RemoteAccessGateway.COOKIE + "="));
            for (String attribute : List.of("Secure", "HttpOnly", "SameSite=Strict", "Path=/", "Max-Age=")) {
                assertTrue(cookieHeader.contains(attribute));
            }
            assertFalse(cookieHeader.contains("Domain="));
            String cookie = cookieHeader.split(";", 2)[0];
            String credential = cookie.substring(cookie.indexOf('=') + 1);
            assertFalse(paired.body().contains(credential));
            assertFalse(paired.body().contains(invitation.token()));
            assertEquals(401, f.post("/api/v1/access/pair", Map.of("token", invitation.token()), null, null).statusCode());
            JsonNode session = json(f.get("/api/v1/access/session", cookie));
            assertEquals("VIEWER", session.path("device").path("role").asText());
            assertEquals(json(paired).path("csrfToken").asText(), session.path("csrfToken").asText());
            assertFalse(session.has("credential"));

            JsonNode projects = json(f.get("/api/v1/projects", cookie));
            assertEquals(1, projects.size());
            assertEquals(f.project.toString(), projects.get(0).path("id").asText());
            assertFalse(projects.get(0).has("workspace"));
            assertEquals(200, f.get("/api/v1/sessions?projectId=" + f.project, cookie).statusCode());
            var denied = f.get("/api/v1/sessions?projectId=" + f.otherProject, cookie);
            assertEquals(404, denied.statusCode());
            assertFalse(denied.body().contains(f.otherProject.toString()));
            assertEquals(400, f.get("/api/v1/runs", cookie).statusCode());
            assertEquals(404, f.get("/api/v1/sessions/" + f.otherSession, cookie).statusCode());
            assertEquals(404, f.get("/api/v1/access/devices", cookie).statusCode());
            assertEquals(404, f.get("/api/v1/workers", cookie).statusCode());
            assertEquals(404, f.get("/api/v1/runtimes/status", cookie).statusCode());
            assertEquals(404, f.get("/api/v1/system/info", cookie).statusCode());
            assertEquals("no-store", paired.headers().firstValue("Cache-Control").orElseThrow());
            assertEquals("DENY", paired.headers().firstValue("X-Frame-Options").orElseThrow());
            assertTrue(paired.headers().firstValue("Content-Security-Policy").orElseThrow().contains("frame-ancestors 'none'"));
        }
    }

    @Test void permissionAndCsrfChecksGuardActualApprovalAndCancelWhileArtifactsRemainText() throws Exception {
        try (Fixture f = new Fixture()) {
            Browser viewer = f.pair(Role.VIEWER, 3600);
            Browser operator = f.pair(Role.OPERATOR, 3600);
            UUID run = f.executions.startRun(f.session, "scoped approval fixture", "approval").run().id();
            f.awaitState(run, RunState.WAITING_APPROVAL);
            UUID approval = f.executions.approvals(run).getFirst().id();
            UUID artifact = UUID.randomUUID();
            f.store.append(run, artifact, "fixture", EventType.ARTIFACT,
                    new EventPayload.Artifact("fixture.txt", "text/plain", "<script>untrusted observation</script>", false, "transport fixture"),
                    RunState.WAITING_APPROVAL, RunState.WAITING_APPROVAL, Instant.now());
            assertEquals(200, f.get("/api/v1/runs/" + run + "/events?after=0&limit=100", viewer.cookie).statusCode());
            var content = f.get("/api/v1/runs/" + run + "/artifacts/" + artifact + "/content", viewer.cookie);
            assertEquals(200, content.statusCode());
            assertTrue(content.headers().firstValue("Content-Type").orElseThrow().startsWith("text/plain"));
            assertEquals("nosniff", content.headers().firstValue("X-Content-Type-Options").orElseThrow());
            String decision = "/api/v1/approvals/" + approval + "/decision";
            assertEquals(403, f.post(decision, Map.of("approved", true), viewer.cookie, viewer.csrf).statusCode());
            assertEquals(403, f.post(decision, Map.of("approved", true), operator.cookie, null).statusCode());
            assertEquals(403, f.post(decision, Map.of("approved", true), operator.cookie, "wrong").statusCode());
            assertEquals(RunState.WAITING_APPROVAL, f.executions.run(run).run().state());
            assertEquals(200, f.post(decision, Map.of("approved", true), operator.cookie, operator.csrf).statusCode());
            f.awaitState(run, RunState.SUCCEEDED);
            var stream = f.get("/api/v1/runs/" + run + "/events/stream?after=0", viewer.cookie);
            assertEquals(200, stream.statusCode());
            assertTrue(stream.body().contains("event: stream-complete"));
            assertTrue(stream.body().contains("event: ARTIFACT"));

            UUID wait = f.executions.startRun(f.session, "cancel fixture", "wait").run().id();
            f.awaitState(wait, RunState.RUNNING);
            assertEquals(403, f.post("/api/v1/runs/" + wait + "/cancel", Map.of(), viewer.cookie, viewer.csrf).statusCode());
            assertEquals(200, f.post("/api/v1/runs/" + wait + "/cancel", Map.of(), operator.cookie, operator.csrf).statusCode());
            f.awaitState(wait, RunState.CANCELED);
            for (String blocked : List.of("/api/v1/runs", "/api/v1/runs/" + run + "/retry", "/api/v1/runs/" + run + "/resume",
                    "/api/v1/projects", "/api/v1/projects/" + f.project + "/execution-authorization", "/api/v1/access/invitations")) {
                assertEquals(404, f.post(blocked, Map.of(), operator.cookie, operator.csrf).statusCode(), blocked);
            }
        }
    }

    @Test void crossOriginNavigationCredentialSubstitutionMalformedBodiesAndPathEscapesAreRefused() throws Exception {
        try (Fixture f = new Fixture()) {
            Browser browser = f.pair(Role.OPERATOR, 3600);
            for (Map<String, String> headers : List.of(Map.of("Origin", "https://attacker.invalid"),
                    Map.of("Sec-Fetch-Site", "cross-site"), Map.of("Sec-Fetch-Site", "same-site"),
                    Map.of("Sec-Fetch-Mode", "navigate", "Sec-Fetch-Dest", "document"), Map.of("Sec-Fetch-Mode", "no-cors"),
                    Map.of("Authorization", "Bearer " + browser.cookie), Map.of("X-Execvori-Token", "local-authority"),
                    Map.of("X-Execvori-Browser", "1"), Map.of("Forwarded", "host=attacker.invalid"),
                    Map.of("X-Forwarded-Host", "attacker.invalid"))) {
                var request = f.request("GET", "/api/v1/projects", null, browser.cookie, null);
                headers.forEach(request::setHeader);
                assertEquals(403, f.client.send(request.build(), HttpResponse.BodyHandlers.ofString()).statusCode(), headers.keySet().toString());
            }
            assertEquals(401, f.get("/api/v1/projects", browser.cookie + "; " + browser.cookie).statusCode());
            assertEquals(401, f.get("/api/v1/projects", RemoteAccessGateway.COOKIE + "=invalid").statusCode());
            for (String body : List.of("{\"token\":1}", "{\"token\":\"a\",\"token\":\"b\"}",
                    "{\"token\":\"a\",\"role\":\"OPERATOR\"}", "{\"token\":\"\\ud800\"}", "{} {}", "[]")) {
                assertEquals(400, f.sendRaw("/api/v1/access/pair", body, null, null, "application/json").statusCode());
            }
            assertEquals(415, f.sendRaw("/api/v1/access/pair", "{}", null, null, "text/plain").statusCode());
            for (String path : List.of("/api/v1/projects?token=secret", "/api/v1/projects?limit=1&limit=2")) {
                assertEquals(400, f.get(path, browser.cookie).statusCode());
            }
            for (String path : List.of("/assets/%2e%2e/application.yml", "/assets/../application.yml", "/api%2fv1/projects", "/application.yml")) {
                assertEquals(404, f.get(path, browser.cookie).statusCode());
            }
            assertEquals(403, f.rawStatus("GET /api/v1/projects HTTP/1.1\r\nHost: attacker.invalid\r\nSec-Fetch-Site: same-origin\r\n\r\n"));
            assertEquals(413, f.rawStatus("POST /api/v1/access/pair HTTP/1.1\r\nHost: " + f.base.getRawAuthority()
                    + "\r\nOrigin: " + f.base + "\r\nSec-Fetch-Site: same-origin\r\nX-Execvori-Remote: 1\r\nContent-Type: application/json\r\nContent-Length: 16385\r\n\r\n"));
        }
    }

    @Test void earlyPostRejectionsRetainTheirTlsResponseWhileSmallBodiesArrive() throws Exception {
        try (Fixture f = new Fixture()) {
            Browser operator = f.pair(Role.OPERATOR, 3600);
            UUID run = f.executions.startRun(f.session, "delayed rejected request", "approval").run().id();
            f.awaitState(run, RunState.WAITING_APPROVAL);
            UUID approval = f.executions.approvals(run).getFirst().id();
            assertEquals("NOT_FOUND", f.delayedPost("/api/v1/access/invitations", "{}",
                    operator.cookie, operator.csrf, 404).path("code").asText());
            assertEquals("CSRF_FORBIDDEN", f.delayedPost("/api/v1/approvals/" + approval + "/decision", "{\"approved\":true}",
                    operator.cookie, "wrong", 403).path("code").asText());
            assertEquals(RunState.WAITING_APPROVAL, f.executions.run(run).run().state());
            assertEquals("PENDING", f.executions.approvals(run).getFirst().status().name());
        }
    }

    @Test void activeSseClosesOnRevocationAndExpiryAndLogoutInvalidatesServerSide() throws Exception {
        try (Fixture f = new Fixture()) {
            UUID run = f.executions.startRun(f.session, "SSE lifetime fixture", "wait").run().id();
            f.awaitState(run, RunState.RUNNING);
            Browser revoked = f.pair(Role.VIEWER, 3600);
            var response = f.client.send(f.request("GET", "/api/v1/runs/" + run + "/events/stream?after=0", null, revoked.cookie, null).build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            assertEquals(200, response.statusCode());
            try (var input = response.body()) {
                f.access.revokeDevice(revoked.device);
                assertTrue(new String(input.readAllBytes(), StandardCharsets.UTF_8).contains("event: access-ended"));
            }
            assertEquals(401, f.get("/api/v1/runs/" + run, revoked.cookie).statusCode());

            Browser expired = f.pair(Role.VIEWER, 60);
            var expiration = f.client.send(f.request("GET", "/api/v1/runs/" + run + "/events/stream?after=0", null, expired.cookie, null).build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            try (var input = expiration.body()) {
                f.clock.advance(Duration.ofSeconds(61));
                assertTrue(new String(input.readAllBytes(), StandardCharsets.UTF_8).contains("event: access-ended"));
            }
            assertEquals(401, f.get("/api/v1/runs/" + run, expired.cookie).statusCode());
            Browser logout = f.pair(Role.OPERATOR, 3600);
            var signedOut = f.post("/api/v1/access/logout", Map.of(), logout.cookie, logout.csrf);
            assertEquals(200, signedOut.statusCode());
            assertTrue(signedOut.headers().firstValue("Set-Cookie").orElseThrow().contains("Max-Age=0"));
            assertEquals(401, f.get("/api/v1/runs/" + run, logout.cookie).statusCode());
            assertFalse(json(f.get("/api/v1/access/session", logout.cookie)).path("authenticated").asBoolean());
        }
    }

    @Test void perDeviceStreamLimitDoesNotConsumeMutationCapacityAndSseCursorIsDurable() throws Exception {
        try (Fixture f = new Fixture()) {
            UUID run = f.executions.startRun(f.session, "bounded streams fixture", "wait").run().id();
            f.awaitState(run, RunState.RUNNING);
            Browser browser = f.pair(Role.OPERATOR, 3600);
            var first = f.client.send(f.request("GET", "/api/v1/runs/" + run + "/events/stream?after=0", null, browser.cookie, null).build(), HttpResponse.BodyHandlers.ofInputStream());
            var second = f.client.send(f.request("GET", "/api/v1/runs/" + run + "/events/stream?after=0", null, browser.cookie, null).build(), HttpResponse.BodyHandlers.ofInputStream());
            try (var one = first.body(); var two = second.body()) {
                assertEquals(200, first.statusCode()); assertEquals(200, second.statusCode());
                assertEquals(429, f.get("/api/v1/runs/" + run + "/events/stream?after=0", browser.cookie).statusCode());
                assertEquals(200, f.post("/api/v1/runs/" + run + "/cancel", Map.of(), browser.cookie, browser.csrf).statusCode());
                f.awaitState(run, RunState.CANCELED);
                assertTrue(new String(one.readAllBytes(), StandardCharsets.UTF_8).contains("event: stream-complete"));
                assertTrue(new String(two.readAllBytes(), StandardCharsets.UTF_8).contains("event: stream-complete"));
            }
            long last = f.executions.events(run, 0, 100).lastSequence();
            var request = f.request("GET", "/api/v1/runs/" + run + "/events/stream?after=0", null, browser.cookie, null).header("Last-Event-ID", Long.toString(last));
            String resumed = f.client.send(request.build(), HttpResponse.BodyHandlers.ofString()).body();
            assertFalse(resumed.contains("event: STATE_CHANGED"));
            assertTrue(resumed.contains("event: stream-complete"));
        }
    }

    @Test void stalledRequestBodyIsClosedWithinTheAbsoluteExchangeBudget() throws Exception {
        for (String path : List.of("/api/v1/access/pair", "/api/v1/access/invitations")) {
            try (Fixture f = new Fixture(); SSLSocket socket = (SSLSocket) tls.getSocketFactory().createSocket("127.0.0.1", f.base.getPort())) {
                var parameters = socket.getSSLParameters(); parameters.setEndpointIdentificationAlgorithm("HTTPS"); socket.setSSLParameters(parameters);
                socket.setSoTimeout(14_000); socket.startHandshake();
                String headers = "POST " + path + " HTTP/1.1\r\nHost: " + f.base.getRawAuthority()
                        + "\r\nOrigin: " + f.base + "\r\nSec-Fetch-Site: same-origin\r\nX-Execvori-Remote: 1"
                        + "\r\nContent-Type: application/json\r\nContent-Length: 100\r\n\r\n{";
                long started = System.nanoTime();
                socket.getOutputStream().write(headers.getBytes(StandardCharsets.US_ASCII)); socket.getOutputStream().flush();
                try { socket.getInputStream().readAllBytes(); }
                catch (java.net.SocketTimeoutException timeout) { fail("The exchange watchdog must close a stalled request", timeout); }
                catch (IOException closed) { /* Closing a blocked TLS exchange can deliver EOF or a reset. */ }
                assertTrue(Duration.ofNanos(System.nanoTime() - started).compareTo(Duration.ofSeconds(13)) < 0);
                assertEquals(200, f.get("/api/v1/access/session", null).statusCode());
            }
        }
    }

    private record Browser(String cookie, String csrf, UUID device) { }
    private static final class MutableClock extends Clock {
        final AtomicReference<Instant> now = new AtomicReference<>(Instant.now());
        void advance(Duration amount) { now.updateAndGet(value -> value.plus(amount)); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId ignored) { return this; }
        @Override public Instant instant() { return now.get(); }
    }
    private static final class Fixture implements AutoCloseable {
        final SqliteExecutionStore store;
        final ExecutionService executions;
        final RemoteAccessService access;
        final RemoteAccessGateway gateway;
        final HttpClient client;
        final URI base;
        final UUID project, otherProject, session, otherSession;
        final MutableClock clock = new MutableClock();
        Fixture() throws Exception {
            Path root = Files.createDirectory(temp.resolve("scope-" + UUID.randomUUID()));
            store = new SqliteExecutionStore(root.resolve("state.db"));
            executions = new ExecutionService(store, 2, List.of(new StubRuntime()));
            access = new RemoteAccessService(store, executions, clock);
            project = executions.createProject("Allowed", root.toString()).id();
            otherProject = executions.createProject("Private unrelated project", temp.toString()).id();
            session = executions.createSession(project, "stub").id();
            otherSession = executions.createSession(otherProject, "stub").id();
            int port;
            try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) { port = socket.getLocalPort(); }
            base = URI.create("https://127.0.0.1:" + port);
            gateway = new RemoteAccessGateway(access, new RemoteAccessProperties(true, "127.0.0.1", port,
                    base.toString(), identity.toString(), password.toString()));
            client = HttpClient.newBuilder().sslContext(tls).connectTimeout(Duration.ofSeconds(3)).build();
        }
        Browser pair(Role role, int seconds) throws Exception {
            var invitation = access.createInvitation("Device " + role, role, List.of(project), 300, seconds);
            var result = post("/api/v1/access/pair", Map.of("token", invitation.token()), null, null);
            assertEquals(200, result.statusCode(), result.body());
            return new Browser(result.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0],
                    json(result).path("csrfToken").asText(), UUID.fromString(json(result).path("device").path("id").asText()));
        }
        HttpRequest.Builder request(String method, String path, String body, String cookie, String csrf) {
            var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(14))
                    .header("Sec-Fetch-Site", "same-origin").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Dest", "empty");
            if (cookie != null) request.header("Cookie", cookie);
            if (csrf != null) request.header("X-Execvori-CSRF", csrf);
            if (method.equals("POST")) request.header("Origin", base.toString()).header("X-Execvori-Remote", "1")
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
            else request.GET();
            return request;
        }
        HttpResponse<String> get(String path, String cookie) throws Exception {
            return client.send(request("GET", path, null, cookie, null).build(), HttpResponse.BodyHandlers.ofString());
        }
        HttpResponse<String> post(String path, Object body, String cookie, String csrf) throws Exception {
            return sendRaw(path, RemoteAccessJson.MAPPER.writeValueAsString(body), cookie, csrf, "application/json");
        }
        HttpResponse<String> sendRaw(String path, String body, String cookie, String csrf, String type) throws Exception {
            return client.send(request("POST", path, body, cookie, csrf).setHeader("Content-Type", type).build(), HttpResponse.BodyHandlers.ofString());
        }
        int rawStatus(String request) throws Exception {
            try (SSLSocket socket = (SSLSocket) tls.getSocketFactory().createSocket("127.0.0.1", base.getPort())) {
                var parameters = socket.getSSLParameters(); parameters.setEndpointIdentificationAlgorithm("HTTPS"); socket.setSSLParameters(parameters);
                socket.setSoTimeout(5000); socket.startHandshake();
                socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII)); socket.getOutputStream().flush();
                String line = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII)).readLine();
                assertNotNull(line); return Integer.parseInt(line.split(" ", 3)[1]);
            }
        }
        JsonNode delayedPost(String path, String body, String cookie, String csrf, int expected) throws Exception {
            try (SSLSocket socket = (SSLSocket) tls.getSocketFactory().createSocket("127.0.0.1", base.getPort())) {
                var parameters = socket.getSSLParameters(); parameters.setEndpointIdentificationAlgorithm("HTTPS"); socket.setSSLParameters(parameters);
                socket.setSoTimeout(5000); socket.startHandshake();
                byte[] entity = body.getBytes(StandardCharsets.UTF_8);
                String headers = "POST " + path + " HTTP/1.1\r\nHost: " + base.getRawAuthority()
                        + "\r\nOrigin: " + base + "\r\nSec-Fetch-Site: same-origin\r\nX-Execvori-Remote: 1"
                        + "\r\nCookie: " + cookie + "\r\nX-Execvori-CSRF: " + csrf
                        + "\r\nContent-Type: application/json\r\nContent-Length: " + entity.length + "\r\nConnection: close\r\n\r\n";
                var output = socket.getOutputStream();
                output.write(headers.getBytes(StandardCharsets.US_ASCII)); output.flush();
                output.write(entity, 0, 1); output.flush();
                // Separate TLS records reproduce clients that finish a small upload after its headers.
                socket.setSoTimeout(200);
                assertThrows(java.net.SocketTimeoutException.class, () -> socket.getInputStream().read(),
                        "Keep the bounded incoming body open until its remaining bytes arrive");
                socket.setSoTimeout(5000);
                output.write(entity, 1, entity.length - 1); output.flush();
                String response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                assertTrue(response.startsWith("HTTP/1.1 " + expected + " "));
                assertTrue(response.toLowerCase(java.util.Locale.ROOT).contains("cache-control: no-store\r\n"));
                int boundary = response.indexOf("\r\n\r\n");
                assertTrue(boundary > 0, "The complete rejection headers must survive TLS closure");
                return RemoteAccessJson.MAPPER.readTree(response.substring(boundary + 4));
            }
        }
        void awaitState(UUID run, RunState state) throws Exception {
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            while (executions.run(run).run().state() != state && System.nanoTime() < end) Thread.sleep(20);
            assertEquals(state, executions.run(run).run().state());
        }
        @Override public void close() { client.close(); gateway.close(); executions.close(); store.close(); }
    }

    private static JsonNode json(HttpResponse<String> result) throws IOException { return RemoteAccessJson.MAPPER.readTree(result.body()); }
    private static Path privateFile(Path path, String text) throws IOException {
        Files.createFile(path); ownerOnly(path); Files.writeString(path, text); return path;
    }
    private static void ownerOnly(Path path) throws IOException {
        if (Files.getFileStore(path).supportsFileAttributeView("posix")) Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
        else {
            var acl = Files.getFileAttributeView(path, AclFileAttributeView.class);
            assertNotNull(acl);
            acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner())
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
        }
    }
}
