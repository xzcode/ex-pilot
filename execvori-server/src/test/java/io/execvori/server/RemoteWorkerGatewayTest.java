package io.execvori.server;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.execvori.control.remote.RemoteCoordinator;
import io.execvori.storage.SqliteExecutionStore;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RemoteWorkerGatewayTest {
    @TempDir Path temp;

    @Test void listenerDefaultsStayDisabledAndPlaintextCannotBindToRemoteAddresses() {
        assertFalse(RemoteWorkerProperties.disabled().enabled());
        assertThrows(IllegalArgumentException.class, () -> new RemoteWorkerProperties(true,
                "0.0.0.0", 0, true, "", "", 30));
        assertThrows(IllegalArgumentException.class, () -> new RemoteWorkerProperties(true,
                "localhost", 0, true, "", "", 30));
        assertThrows(IllegalArgumentException.class, () -> new RemoteWorkerProperties(true,
                "127.0.0.1", 0, false, "", "", 30));
        assertThrows(IllegalArgumentException.class, () -> new RemoteWorkerProperties(true,
                "127.0.0.1", 0, true, "ignored.p12", "ignored.password", 30));
    }

    @Test void realTlsRequiresTrustAndOnlyExposesAuthenticatedWorkerProtocol() throws Exception {
        Path passwordFile = privateFile("tls-password.txt", "fixture-password-for-local-tls\n");
        Path keyStoreFile = generateIdentity(passwordFile);
        KeyStore trust = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(keyStoreFile)) {
            trust.load(input, "fixture-password-for-local-tls".toCharArray());
        }
        String expectedFingerprint = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(trust.getCertificate("worker-gateway").getEncoded()));
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(trust);
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(null, factory.getTrustManagers(), null);
        try (SqliteExecutionStore store = new SqliteExecutionStore(temp.resolve("tls.db"))) {
            RemoteCoordinator coordinator = new RemoteCoordinator(store, store, Duration.ofSeconds(30));
            RemoteWorkerProperties properties = new RemoteWorkerProperties(true, "127.0.0.1", 0,
                    false, keyStoreFile.toString(), passwordFile.toString(), 30);
            try (RemoteWorkerGateway gateway = new RemoteWorkerGateway(coordinator, properties);
                 HttpClient client = HttpClient.newBuilder().sslContext(tls).connectTimeout(Duration.ofSeconds(3)).build();
                 HttpClient untrusted = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()) {
                URI base = URI.create("https://127.0.0.1:" + gateway.status().port());
                assertTrue(gateway.status().listening());
                assertTrue(gateway.status().tls());
                assertEquals(expectedFingerprint, gateway.status().certificateSha256());
                assertThrows(IOException.class, () -> send(untrusted, base, "/worker/v1/poll", "{}", null));
                assertEquals(404, send(client, base, "/api/v1/projects", "{}", null).statusCode());
                assertEquals(404, send(client, base, "/actuator/health", "{}", null).statusCode());
                assertEquals(404, send(client, base, "/worker/v1/poll?workerId=forged", "{}", null).statusCode());
                assertEquals(401, send(client, base, "/worker/v1/poll", "{}", null).statusCode());

                var invitation = coordinator.createEnrollment("TLS fixture worker", 600);
                String credential = RemoteCoordinator.newSecret();
                String enroll = json(Map.of("token", invitation.token(), "credential", credential));
                HttpResponse<String> registered = send(client, base, "/worker/v1/enroll", enroll, null);
                assertEquals(200, registered.statusCode(), registered.body());
                JsonNode worker = RemoteWorkerJson.read(registered.body().getBytes(StandardCharsets.UTF_8));
                assertTrue(worker.path("createdAt").isTextual(), "Protocol timestamps must use ISO text");
                assertFalse(registered.body().contains(credential));
                assertFalse(registered.body().contains(invitation.token()));
                assertEquals("no-store", registered.headers().firstValue("Cache-Control").orElseThrow());
                assertEquals(200, send(client, base, "/worker/v1/enroll", enroll, null).statusCode(),
                        "A lost enrollment response can be recovered only with the same credential");

                UUID bootId = UUID.randomUUID();
                String hello = json(Map.of("bootId", bootId, "workspaces", java.util.List.of(
                        Map.of("id", "checkout", "path", temp.toString(), "runtimes", java.util.List.of("stub", "native-api")))));
                assertEquals(200, send(client, base, "/worker/v1/hello", hello, credential).statusCode());
                assertEquals(200, send(client, base, "/worker/v1/poll", json(Map.of("bootId", bootId)), credential).statusCode());
                assertEquals(401, send(client, base, "/worker/v1/poll", json(Map.of("bootId", bootId)),
                        RemoteCoordinator.newSecret()).statusCode());
                coordinator.revoke(UUID.fromString(worker.path("id").textValue()));
                assertEquals(401, send(client, base, "/worker/v1/poll", json(Map.of("bootId", bootId)), credential).statusCode());
            }
        }
    }

    @Test void boundedStrictRequestsRefuseBrowserAuthorityAndIdentityInjection() throws Exception {
        try (SqliteExecutionStore store = new SqliteExecutionStore(temp.resolve("http.db"))) {
            RemoteCoordinator coordinator = new RemoteCoordinator(store, store, Duration.ofSeconds(30));
            try (RemoteWorkerGateway gateway = new RemoteWorkerGateway(coordinator,
                        new RemoteWorkerProperties(true, "127.0.0.1", 0, true, "", "", 30));
                 HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()) {
                URI base = URI.create("http://127.0.0.1:" + gateway.status().port());
                var invitation = coordinator.createEnrollment("HTTP fixture worker", 600);
                String credential = RemoteCoordinator.newSecret();
                coordinator.enroll(invitation.token(), credential);
                UUID bootId = UUID.randomUUID();
                assertEquals(400, send(client, base, "/worker/v1/poll",
                        json(Map.of("bootId", bootId, "workerId", UUID.randomUUID())), credential).statusCode());
                assertEquals(400, send(client, base, "/worker/v1/poll",
                        "{\"bootId\":\"" + bootId + "\",\"bootId\":\"" + bootId + "\"}", credential).statusCode());
                assertEquals(400, send(client, base, "/worker/v1/poll",
                        "{\"bootId\":\"" + bootId + "\"} {}", credential).statusCode());
                assertEquals(413, declaredSizeStatus(base, "/worker/v1/hello", 65_537, credential));
                assertEquals(413, declaredSizeStatus(base, "/worker/v1/frame", 1_048_577, credential));
                HttpRequest browser = HttpRequest.newBuilder(base.resolve("/worker/v1/poll"))
                        .timeout(Duration.ofSeconds(5)).header("Content-Type", "application/json")
                        .header("Authorization", "Bearer " + credential).header("Origin", base.toString())
                        .POST(HttpRequest.BodyPublishers.ofString(json(Map.of("bootId", bootId)))).build();
                assertEquals(403, client.send(browser, HttpResponse.BodyHandlers.ofString()).statusCode());
                HttpRequest read = HttpRequest.newBuilder(base.resolve("/worker/v1/poll"))
                        .timeout(Duration.ofSeconds(5)).GET().build();
                assertEquals(405, client.send(read, HttpResponse.BodyHandlers.ofString()).statusCode());
                HttpRequest media = HttpRequest.newBuilder(base.resolve("/worker/v1/poll"))
                        .timeout(Duration.ofSeconds(5)).header("Content-Type", "text/plain")
                        .header("Authorization", "Bearer " + credential)
                        .POST(HttpRequest.BodyPublishers.ofString("{}")).build();
                assertEquals(415, client.send(media, HttpResponse.BodyHandlers.ofString()).statusCode());
            }
        }
    }

    @Test void tlsSecretsMustBePrivateAndGatewayDoesNotDowngradeOnConfigurationFailure() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.getFileStore(temp).supportsFileAttributeView("posix"),
                "Owner-only POSIX mode validation is unavailable on this filesystem");
        Path password = Files.writeString(temp.resolve("public-password.txt"), "fixture-only");
        Files.setPosixFilePermissions(password, PosixFilePermissions.fromString("rw-r--r--"));
        Path keyStore = privateFile("invalid.p12", "invalid test input");
        try (SqliteExecutionStore store = new SqliteExecutionStore(temp.resolve("private.db"))) {
            RemoteCoordinator coordinator = new RemoteCoordinator(store, store, Duration.ofSeconds(30));
            assertThrows(IllegalStateException.class, () -> new RemoteWorkerGateway(coordinator,
                    new RemoteWorkerProperties(true, "127.0.0.1", 0, false,
                            keyStore.toString(), password.toString(), 30)));
        }
    }

    private Path privateFile(String name, String content) throws IOException {
        Path path = temp.resolve(name);
        if (Files.getFileStore(temp).supportsFileAttributeView("posix")) {
            Files.createFile(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } else Files.createFile(path);
        ownerOnly(path);
        Files.writeString(path, content);
        return path;
    }

    private Path generateIdentity(Path password) throws Exception {
        boolean windows = System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("win");
        Path keytool = Path.of(System.getProperty("java.home"), "bin", windows ? "keytool.exe" : "keytool");
        assertTrue(Files.isRegularFile(keytool), "TLS acceptance requires the current JDK keytool");
        Path output = temp.resolve("keytool.log");
        Path keyStore = temp.resolve("gateway.p12");
        Process process = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", "worker-gateway",
                "-keyalg", "RSA", "-keysize", "2048", "-validity", "2", "-dname", "CN=localhost",
                "-ext", "SAN=ip:127.0.0.1,dns:localhost", "-storetype", "PKCS12", "-keystore", keyStore.toString(),
                "-storepass:file", password.toString(), "-noprompt")
                .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "Local keytool must finish within its test budget");
            assertEquals(0, process.exitValue(), () -> {
                try { return Files.readString(output); } catch (IOException ignored) { return "keytool failed"; }
            });
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
            }
        }
        ownerOnly(keyStore);
        return keyStore;
    }

    private static void ownerOnly(Path path) throws IOException {
        if (Files.getFileStore(path).supportsFileAttributeView("posix")) {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
        } else {
            var acl = Files.getFileAttributeView(path, AclFileAttributeView.class);
            assertNotNull(acl, "TLS fixture requires POSIX or ACL private files");
            acl.setAcl(java.util.List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner())
                    .setPermissions(java.util.EnumSet.allOf(AclEntryPermission.class)).build()));
        }
    }

    private static String json(Object value) throws IOException {
        return RemoteWorkerJson.MAPPER.writeValueAsString(value);
    }

    private static int declaredSizeStatus(URI base, String path, long bytes, String credential) throws IOException {
        // The listener rejects an oversized declared body immediately, without draining it.
        // Sending that body concurrently can reset the socket before a client reads the 413.
        // Headers alone prove rejection occurs before any request-body bytes are required.
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(base.getHost(), base.getPort()), 3000);
            socket.setSoTimeout(5000);
            String headers = "POST " + path + " HTTP/1.1\r\nHost: " + base.getHost() + ":" + base.getPort()
                    + "\r\nContent-Type: application/json\r\nAuthorization: Bearer " + credential
                    + "\r\nContent-Length: " + bytes + "\r\nConnection: close\r\n\r\n";
            socket.getOutputStream().write(headers.getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            String status = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII)).readLine();
            assertNotNull(status, "The listener must respond before reading the declared oversized body");
            String[] fields = status.split(" ", 3);
            assertTrue(fields.length >= 2 && fields[0].equals("HTTP/1.1"), "Expected an HTTP status line");
            return Integer.parseInt(fields[1]);
        }
    }

    private static HttpResponse<String> send(HttpClient client, URI base, String path, String body,
                                             String credential) throws Exception {
        var request = HttpRequest.newBuilder(base.resolve(path)).timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        if (credential != null) request.header("Authorization", "Bearer " + credential);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
