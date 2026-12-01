package io.execvori.server.worker;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import io.execvori.control.remote.RemoteCoordinator;
import io.execvori.runtime.nativeapi.NativeOptions;
import io.execvori.server.RemoteWorkerGateway;
import io.execvori.server.RemoteWorkerProperties;
import io.execvori.storage.SqliteExecutionStore;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Real HTTP/TLS and filesystem boundary checks for the outbound-only Worker client. */
class RemoteWorkerClientTest {
    @TempDir Path temporary;

    @Test void exactCertificatePinStillRequiresTheConfiguredHostname() throws Exception {
        Path temp = temporary.toRealPath();
        Path password = temp.resolve("password.txt");
        PrivateWorkerFiles.write(password, "fixture-password-for-client\n".getBytes(StandardCharsets.UTF_8));
        Path keyStore = generateIdentity(temp, password);
        try (SqliteExecutionStore store = new SqliteExecutionStore(temp.resolve("controller.db"))) {
            RemoteCoordinator coordinator = new RemoteCoordinator(store, store, Duration.ofSeconds(30));
            try (RemoteWorkerGateway gateway = new RemoteWorkerGateway(coordinator,
                    new RemoteWorkerProperties(true, "127.0.0.1", 0, false,
                            keyStore.toString(), password.toString(), 30))) {
                URI validOrigin = URI.create("https://localhost:" + gateway.status().port());
                String pin = gateway.status().certificateSha256();
                var enrollment = coordinator.createEnrollment("Pinned client fixture", 600);
                String credential = RemoteCoordinator.newSecret();
                try (RemoteWorkerHttp good = new RemoteWorkerHttp(httpConfig(validOrigin, pin))) {
                    var worker = good.post("enroll", Map.of("token", enrollment.token(), "credential", credential), null);
                    assertTrue(worker.path("id").isTextual());
                    assertFalse(worker.toString().contains(credential));
                }
                try (RemoteWorkerHttp wrongPin = new RemoteWorkerHttp(httpConfig(validOrigin, "0".repeat(64)))) {
                    IOException refusal = assertThrows(IOException.class,
                            () -> wrongPin.post("poll", Map.of("bootId", java.util.UUID.randomUUID()), credential));
                    assertTrue(hasTlsFailure(refusal), "The wrong certificate must fail TLS identity verification");
                }
                // The fixture certificate contains only dns:localhost, not an IP SAN.
                // A matching certificate digest does not permit using a different server identity.
                try (RemoteWorkerHttp wrongHost = new RemoteWorkerHttp(httpConfig(
                        URI.create("https://127.0.0.1:" + gateway.status().port()), pin))) {
                    IOException refusal = assertThrows(IOException.class,
                            () -> wrongHost.post("poll", Map.of("bootId", java.util.UUID.randomUUID()), credential));
                    assertTrue(hasTlsFailure(refusal), "The wrong hostname must fail the TLS handshake, not just an unrelated operation");
                }
            }
        }
    }

    @Test void responseLimitRedirectAndCompleteJsonAreEnforced() throws Exception {
        AtomicBoolean redirectFollowed = new AtomicBoolean();
        HttpServer fixture = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        fixture.createContext("/worker/v1/enroll", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set("Location", "/should-not-follow");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        fixture.createContext("/should-not-follow", exchange -> { redirectFollowed.set(true); exchange.close(); });
        fixture.createContext("/worker/v1/hello", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] body = new byte[RemoteWorkerHttp.MAX_BYTES + 1];
            java.util.Arrays.fill(body, (byte) ' ');
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try { exchange.getResponseBody().write(body); }
            catch (IOException boundedClientClosed) { /* The client must cancel the oversized response. */ }
            finally { exchange.close(); }
        });
        fixture.createContext("/worker/v1/poll", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] body = "{\"lease\":null,\"leaseSeconds\":30} {\"unexpected\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        fixture.start();
        try (RemoteWorkerHttp http = new RemoteWorkerHttp(httpConfig(
                URI.create("http://127.0.0.1:" + fixture.getAddress().getPort()), ""))) {
            var rejected = assertThrows(RemoteWorkerHttp.Refused.class, () -> http.post("enroll", Map.of(), null));
            assertEquals(302, rejected.status());
            assertFalse(redirectFollowed.get());
            assertThrows(IOException.class, () -> http.post("hello", Map.of(), null));
            assertThrows(IOException.class, () -> http.post("poll", Map.of(), null), "A complete single JSON value is required");
        } finally {
            fixture.stop(0);
        }
    }

    @Test void completeResponseBodyMustFinishWithinTheRequestBudget() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        HttpServer fixture = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        var fixtureThreads = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon(true).factory());
        fixture.setExecutor(fixtureThreads);
        fixture.createContext("/worker/v1/poll", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write('{');
            exchange.getResponseBody().flush();
            try { release.await(15, TimeUnit.SECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            finally { exchange.close(); }
        });
        fixture.start();
        try (RemoteWorkerHttp http = new RemoteWorkerHttp(httpConfig(
                URI.create("http://127.0.0.1:" + fixture.getAddress().getPort()), ""))) {
            assertTimeoutPreemptively(Duration.ofSeconds(8),
                    () -> assertThrows(IOException.class, () -> http.post("poll", Map.of(), null)),
                    "Receiving headers must not remove the five-second complete-body deadline");
        } finally {
            release.countDown();
            fixture.stop(0);
            fixtureThreads.shutdownNow();
        }
    }

    @Test void configuredScopesRejectOverlapAndRetainDirectoryIdentity() throws Exception {
        Path temp = temporary.toRealPath();
        Path workspace = Files.createDirectory(temp.resolve("checkout"));
        Path nested = Files.createDirectory(workspace.resolve("nested"));
        Path state = temp.resolve("state");
        Path file = config(temp, "http://127.0.0.1:7830", state, Map.of("checkout", workspace));
        RemoteWorkerConfig accepted = RemoteWorkerConfig.read(file);
        accepted.workspaces().get("checkout").verify();
        assertThrows(IllegalArgumentException.class, () -> RemoteWorkerConfig.read(config(temp,
                "http://127.0.0.1:7830", nested, Map.of("checkout", workspace))));
        assertThrows(IllegalArgumentException.class, () -> RemoteWorkerConfig.read(config(temp,
                "http://127.0.0.1:7830", state, Map.of("checkout", workspace, "nested", nested))));
        assertThrows(IllegalArgumentException.class, () -> RemoteWorkerConfig.read(config(temp,
                "http://192.0.2.10:7830", state, Map.of("checkout", workspace))));
        assertThrows(IllegalArgumentException.class, () -> RemoteWorkerConfig.read(config(temp,
                "http://secret@127.0.0.1:7830", state, Map.of("checkout", workspace))));
        Files.move(workspace, temp.resolve("prior-checkout"));
        Files.createDirectory(workspace);
        assertThrows(IOException.class, accepted.workspaces().get("checkout")::verify,
                "Replacing a directory at the same path must not preserve its authorization");
    }

    @Test void symbolicLinksCannotRedirectConfigurationWorkspaceOrPrivateJournal() throws Exception {
        Path temp = temporary.toRealPath();
        Path actual = Files.createDirectory(temp.resolve("actual-checkout"));
        Path alias = temp.resolve("linked-checkout");
        try { Files.createSymbolicLink(alias, actual); }
        catch (IOException | UnsupportedOperationException unavailable) {
            Assumptions.assumeTrue(false, "This host does not grant symbolic-link creation to the test process");
        }
        Path state = temp.resolve("state");
        assertThrows(IllegalArgumentException.class, () -> RemoteWorkerConfig.read(config(temp,
                "http://127.0.0.1:7830", state, Map.of("checkout", alias))));
        Path valid = config(temp, "http://127.0.0.1:7830", state, Map.of("checkout", actual));
        Path linkedConfig = Files.createSymbolicLink(temp.resolve("linked-config.json"), valid);
        assertThrows(IOException.class, () -> RemoteWorkerConfig.read(linkedConfig));
        Path target = Files.writeString(temp.resolve("unrelated-file.txt"), "unchanged");
        Path linkedJournal = Files.createSymbolicLink(temp.resolve("linked-journal.json"), target);
        assertThrows(IOException.class, () -> PrivateWorkerFiles.write(linkedJournal, "replacement".getBytes(StandardCharsets.UTF_8)));
        assertEquals("unchanged", Files.readString(target));
        if (Files.getFileStore(target).supportsFileAttributeView("posix")) {
            Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("rw-r--r--"));
            assertThrows(IOException.class, () -> PrivateWorkerFiles.restrict(linkedJournal, false));
            assertEquals(PosixFilePermissions.fromString("rw-r--r--"), Files.getPosixFilePermissions(target),
                    "Reject a symlink before permission changes; do not chmod its target");
        }
    }

    private RemoteWorkerConfig httpConfig(URI origin, String pin) {
        return new RemoteWorkerConfig(origin, pin, origin.getScheme().equals("http"), temporary.resolve("unused-state"),
                null, Map.of(), NativeOptions.disabled());
    }

    private static boolean hasTlsFailure(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof javax.net.ssl.SSLHandshakeException || cause instanceof java.security.cert.CertificateException) return true;
        }
        return false;
    }

    private static Path config(Path temp, String controller, Path state, Map<String, Path> workspaces) throws IOException {
        Map<String, Object> roots = new java.util.LinkedHashMap<>();
        workspaces.forEach((id, path) -> roots.put(id, Map.of("path", path.toString(), "runtimes", List.of("stub"))));
        Path file = temp.resolve("worker-config-" + java.util.UUID.randomUUID() + ".json");
        Files.writeString(file, RemoteWorkerConfig.JSON.writeValueAsString(Map.of("controller", controller,
                "allowLoopbackHttp", true, "stateDirectory", state.toString(), "workspaces", roots)));
        return file;
    }

    private static Path generateIdentity(Path temp, Path password) throws Exception {
        String executable = System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("win") ? "keytool.exe" : "keytool";
        Path keytool = Path.of(System.getProperty("java.home"), "bin", executable);
        Path keyStore = temp.resolve("gateway.p12");
        Path log = temp.resolve("keytool.log");
        Process process = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", "gateway",
                "-keyalg", "RSA", "-keysize", "2048", "-validity", "2", "-dname", "CN=localhost",
                "-ext", "SAN=dns:localhost", "-storetype", "PKCS12", "-keystore", keyStore.toString(),
                "-storepass:file", password.toString(), "-noprompt")
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "Local TLS certificate generation exceeded its test budget");
            assertEquals(0, process.exitValue(), () -> {
                try { return Files.readString(log); } catch (IOException ignored) { return "keytool failed"; }
            });
        } finally {
            if (process.isAlive()) { process.destroyForcibly(); process.waitFor(5, TimeUnit.SECONDS); }
        }
        PrivateWorkerFiles.restrict(keyStore, false);
        return keyStore;
    }
}
