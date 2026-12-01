package io.execvori.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import io.execvori.control.remote.RemoteCoordinator;
import io.execvori.control.remote.RemoteProtocol.Workspace;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreException;
import io.execvori.control.store.StoreNotFoundException;
import io.execvori.storage.RemoteFrameCodec;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/** A separate authenticated Worker listener. It never forwards requests to the local management API. */
public final class RemoteWorkerGateway implements AutoCloseable {
    private static final int ORDINARY_BODY_LIMIT = 65_536;
    private static final int FRAME_BODY_LIMIT = 1_048_576;
    private static final int RESPONSE_LIMIT = 1_048_576;
    private static final Set<String> ROUTES = Set.of("/worker/v1/enroll", "/worker/v1/hello",
            "/worker/v1/poll", "/worker/v1/heartbeat", "/worker/v1/frame");
    private final RemoteCoordinator coordinator;
    private final RemoteWorkerProperties settings;
    private final RemoteFrameCodec frames = new RemoteFrameCodec();
    private final AtomicBoolean closed = new AtomicBoolean();
    private HttpServer server;
    private ThreadPoolExecutor requests;
    private ScheduledExecutorService deadlines;
    private String certificateSha256;

    public RemoteWorkerGateway(RemoteCoordinator coordinator, RemoteWorkerProperties settings) {
        this.coordinator = Objects.requireNonNull(coordinator);
        this.settings = Objects.requireNonNull(settings);
        if (!settings.enabled()) return;
        configureHttpLimits();
        try {
            InetSocketAddress address = new InetSocketAddress(settings.bindAddress(), settings.port());
            if (settings.allowLoopbackHttp()) {
                server = HttpServer.create(address, 64);
            } else {
                TlsIdentity identity = tlsIdentity(settings);
                certificateSha256 = identity.certificateSha256();
                HttpsServer secure = HttpsServer.create(address, 64);
                secure.setHttpsConfigurator(new HttpsConfigurator(identity.context()) {
                    @Override public void configure(HttpsParameters parameters) {
                        var tls = getSSLContext().getDefaultSSLParameters();
                        tls.setProtocols(new String[] {"TLSv1.3", "TLSv1.2"});
                        tls.setNeedClientAuth(false);
                        parameters.setSSLParameters(tls);
                    }
                });
                server = secure;
            }
            requests = new ThreadPoolExecutor(16, 16, 0, TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(48), Thread.ofPlatform().daemon(true).name("remote-http-", 0).factory(),
                    new ThreadPoolExecutor.AbortPolicy());
            deadlines = Executors.newSingleThreadScheduledExecutor(
                    Thread.ofPlatform().daemon(true).name("remote-http-deadline").factory());
            server.setExecutor(requests);
            server.createContext("/", this::handle);
            server.start();
        } catch (Exception failure) {
            close();
            // TLS input paths and passwords do not enter a transport response or initialization diagnostic.
            throw new IllegalStateException("The Worker listener could not start; verify its bind address and private TLS files",
                    failure);
        }
    }

    public record Status(boolean enabled, boolean listening, String address, int port,
                         boolean tls, String certificateSha256, int leaseSeconds) { }

    public Status status() {
        boolean listening = server != null && !closed.get();
        return new Status(settings.enabled(), listening, settings.address(),
                listening ? server.getAddress().getPort() : settings.port(),
                settings.enabled() && !settings.allowLoopbackHttp(), certificateSha256, settings.leaseSeconds());
    }

    /** Must run before the first JDK HttpServer is created; stricter supplied limits are retained.
     * OpenJDK 21 ServerImpl converts maxReqTime/maxRspTime from seconds, despite older API text
     * describing milliseconds. The request watchdog below is independent of these JVM-wide limits.
     */
    public static synchronized void configureHttpLimits() {
        lowerLimit("jdk.httpserver.maxConnections", 64);
        lowerLimit("sun.net.httpserver.maxReqHeaders", 32);
        lowerLimit("sun.net.httpserver.maxReqHeaderSize", 16_384);
        lowerLimit("sun.net.httpserver.maxReqTime", 10);
        lowerLimit("sun.net.httpserver.maxRspTime", 10);
        lowerLimit("sun.net.httpserver.idleInterval", 10);
        System.setProperty("sun.net.httpserver.maxIdleConnections", "0");
        System.setProperty("sun.net.httpserver.drainAmount", "0");
    }

    private static void lowerLimit(String key, long maximum) {
        long configured;
        try { configured = Long.parseLong(System.getProperty(key, "0")); }
        catch (NumberFormatException invalid) { configured = 0; }
        if (configured <= 0 || configured > maximum) System.setProperty(key, Long.toString(maximum));
    }

    private void handle(HttpExchange exchange) throws IOException {
        var deadline = deadlines.schedule(exchange::close, 10, TimeUnit.SECONDS);
        Reply response = new Reply(exchange);
        try {
            String path = exchange.getRequestURI().getRawPath();
            if (!ROUTES.contains(path) || exchange.getRequestURI().getRawQuery() != null) {
                response.reject(404, "NOT_FOUND", "The Worker protocol resource does not exist");
                return;
            }
            if (!"POST".equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Allow", "POST");
                response.reject(405, "METHOD_NOT_ALLOWED", "Worker protocol requests use POST");
                return;
            }
            Headers headers = exchange.getRequestHeaders();
            // Browser sessions and worker credentials have independent authority. No CORS is exposed.
            if (headers.containsKey("Origin") || headers.containsKey("Cookie")
                    || headers.containsKey("Sec-Fetch-Site")) {
                response.reject(403, "WORKER_CLIENT_REQUIRED", "The Worker listener accepts dedicated Worker clients");
                return;
            }
            String credential = path.endsWith("/enroll") ? null : credential(headers);
            String media = single(headers, "Content-Type");
            if (media == null || !media.matches("(?i)application/json(?:;\\s*charset=utf-8)?")) {
                response.reject(415, "UNSUPPORTED_MEDIA_TYPE", "Use Content-Type: application/json");
                return;
            }
            if (headers.containsKey("Content-Encoding")) {
                response.reject(415, "UNSUPPORTED_ENCODING", "Compressed Worker requests are not accepted");
                return;
            }
            int maximum = path.endsWith("/frame") ? FRAME_BODY_LIMIT : ORDINARY_BODY_LIMIT;
            byte[] body = boundedBody(exchange, maximum);
            JsonNode json = RemoteWorkerJson.read(body);
            Object reply = dispatch(path, credential, json);
            response.complete(reply);
        } catch (TooLarge rejected) {
            response.reject(413, "REQUEST_TOO_LARGE", "The Worker request exceeds its operation limit");
        } catch (SecurityException rejected) {
            exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
            response.reject(401, "WORKER_AUTHENTICATION_REQUIRED", "A current Worker credential or enrollment token is required");
        } catch (StoreNotFoundException rejected) {
            response.reject(404, "NOT_FOUND", "The Worker protocol resource does not exist");
        } catch (StoreConflictException rejected) {
            response.reject(409, "WORKER_CONFLICT", "The request conflicts with the current Worker or lease state");
        } catch (IllegalArgumentException rejected) {
            response.reject(400, "INVALID_WORKER_REQUEST", "The Worker request does not match its protocol schema");
        } catch (StoreException failure) {
            response.reject(503, "WORKER_STORE_UNAVAILABLE", "The Worker operation could not be committed; its outcome is unconfirmed");
        } catch (IOException rejected) {
            response.reject(400, "INVALID_WORKER_REQUEST", "A complete valid JSON request is required");
        } catch (RuntimeException failure) {
            response.reject(503, "WORKER_OPERATION_UNCONFIRMED", "The Worker operation has an unconfirmed outcome");
        } finally {
            deadline.cancel(false);
            exchange.close();
        }
    }

    private Object dispatch(String path, String credential, JsonNode body) throws IOException {
        return switch (path) {
            case "/worker/v1/enroll" -> {
                RemoteWorkerJson.object(body, Set.of("token", "credential"));
                yield coordinator.enroll(RemoteWorkerJson.text(body, "token", 43),
                        RemoteWorkerJson.text(body, "credential", 43));
            }
            case "/worker/v1/hello" -> {
                RemoteWorkerJson.object(body, Set.of("bootId", "workspaces"));
                yield coordinator.hello(credential, RemoteWorkerJson.uuid(body, "bootId"), workspaces(body));
            }
            case "/worker/v1/poll" -> {
                RemoteWorkerJson.object(body, Set.of("bootId"));
                yield coordinator.poll(credential, RemoteWorkerJson.uuid(body, "bootId"));
            }
            case "/worker/v1/heartbeat" -> {
                RemoteWorkerJson.object(body, Set.of("bootId", "leaseId", "generation"));
                yield coordinator.heartbeat(credential, RemoteWorkerJson.uuid(body, "bootId"),
                        RemoteWorkerJson.uuid(body, "leaseId"), RemoteWorkerJson.number(body, "generation", 1, Long.MAX_VALUE));
            }
            case "/worker/v1/frame" -> {
                RemoteWorkerJson.object(body, Set.of("bootId", "leaseId", "generation", "frame"));
                JsonNode frame = body.get("frame");
                if (frame == null || !frame.isObject()) throw new IllegalArgumentException("A frame object is required");
                yield coordinator.frame(credential, RemoteWorkerJson.uuid(body, "bootId"),
                        RemoteWorkerJson.uuid(body, "leaseId"), RemoteWorkerJson.number(body, "generation", 1, Long.MAX_VALUE),
                        frames.decode(frame.toString()));
            }
            default -> throw new IllegalArgumentException("Unknown Worker operation");
        };
    }

    private static List<Workspace> workspaces(JsonNode body) {
        JsonNode input = body.get("workspaces");
        if (input == null || !input.isArray() || input.isEmpty() || input.size() > 128) {
            throw new IllegalArgumentException("A bounded Worker workspace catalogue is required");
        }
        List<Workspace> values = new ArrayList<>();
        for (JsonNode workspace : input) {
            RemoteWorkerJson.object(workspace, Set.of("id", "path", "runtimes"));
            JsonNode profiles = workspace.get("runtimes");
            if (profiles == null || !profiles.isArray() || profiles.isEmpty() || profiles.size() > 2) {
                throw new IllegalArgumentException("An explicit runtime allowlist is required");
            }
            List<String> runtimes = new ArrayList<>();
            for (JsonNode profile : profiles) {
                if (!profile.isTextual() || profile.textValue().length() > 32) {
                    throw new IllegalArgumentException("Invalid Worker runtime profile");
                }
                runtimes.add(profile.textValue());
            }
            values.add(new Workspace(RemoteWorkerJson.text(workspace, "id", 64),
                    RemoteWorkerJson.text(workspace, "path", 4096), runtimes));
        }
        return List.copyOf(values);
    }

    private static String credential(Headers headers) {
        String authorization = single(headers, "Authorization");
        if (authorization == null || !authorization.matches("Bearer [A-Za-z0-9_-]{43}")) {
            throw new SecurityException("Worker authentication required");
        }
        return authorization.substring(7);
    }

    private static String single(Headers headers, String field) {
        List<String> values = headers.get(field);
        return values != null && values.size() == 1 ? values.getFirst() : null;
    }

    private static byte[] boundedBody(HttpExchange exchange, int maximum) throws IOException {
        List<String> sizes = exchange.getRequestHeaders().get("Content-Length");
        if (sizes != null) {
            if (sizes.size() != 1 || !sizes.getFirst().matches("[0-9]{1,12}")) {
                throw new IllegalArgumentException("Invalid request size");
            }
            if (Long.parseLong(sizes.getFirst()) > maximum) throw new TooLarge();
        }
        byte[] bytes = exchange.getRequestBody().readNBytes(maximum + 1);
        if (bytes.length > maximum) throw new TooLarge();
        if (bytes.length == 0) throw new IllegalArgumentException("A JSON body is required");
        return bytes;
    }

    /** Response encoding happens after an operation may have committed, never in input validation. */
    static final class Reply {
        private final HttpExchange exchange;
        private boolean started;

        Reply(HttpExchange exchange) { this.exchange = exchange; }

        void complete(Object value) {
            try {
                send(200, value);
            } catch (IOException | RuntimeException unavailable) {
                try {
                    reject(503, "WORKER_OPERATION_UNCONFIRMED", "The Worker operation has an unconfirmed outcome");
                } catch (IOException | RuntimeException disconnected) {
                    // No valid acknowledgement can be delivered. The enclosing handler closes the exchange.
                }
            }
        }

        void reject(int status, String code, String message) throws IOException {
            if (!started) send(status, new ApiError(code, message));
        }

        private void send(int status, Object value) throws IOException {
            byte[] bytes = RemoteWorkerJson.MAPPER.writeValueAsBytes(value);
            if (bytes.length > RESPONSE_LIMIT) throw new IOException("Worker response exceeds its limit");
            Headers headers = exchange.getResponseHeaders();
            headers.set("Content-Type", "application/json;charset=UTF-8");
            headers.set("Cache-Control", "no-store");
            headers.set("X-Content-Type-Options", "nosniff");
            headers.set("Referrer-Policy", "no-referrer");
            headers.set("Connection", "close");
            // Even sendResponseHeaders itself may fail after partially writing the response.
            started = true;
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private record TlsIdentity(SSLContext context, String certificateSha256) { }

    private static TlsIdentity tlsIdentity(RemoteWorkerProperties settings) throws Exception {
        Path keyStoreFile = Path.of(settings.keyStore()).toAbsolutePath().normalize();
        Path passwordFile = Path.of(settings.keyStorePasswordFile()).toAbsolutePath().normalize();
        requirePrivateFile(keyStoreFile, 16 * 1024 * 1024);
        requirePrivateFile(passwordFile, 4096);
        byte[] passwordBytes;
        try (InputStream input = Files.newInputStream(passwordFile, LinkOption.NOFOLLOW_LINKS)) {
            passwordBytes = input.readNBytes(4097);
        }
        if (passwordBytes.length == 0 || passwordBytes.length > 4096) throw new IllegalArgumentException("Invalid TLS password file");
        char[] password = null;
        try {
            var decoded = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(passwordBytes));
            int length = decoded.remaining();
            if (length > 0 && decoded.get(length - 1) == '\n') --length;
            if (length > 0 && decoded.get(length - 1) == '\r') --length;
            if (length == 0) throw new IllegalArgumentException("An empty TLS password is not supported");
            password = new char[length];
            decoded.get(password);
            if (decoded.hasArray()) Arrays.fill(decoded.array(), '\0');
            KeyStore keyStore = KeyStore.getInstance("PKCS12");
            try (InputStream input = Files.newInputStream(keyStoreFile, LinkOption.NOFOLLOW_LINKS)) {
                keyStore.load(input, password);
            }
            X509Certificate certificate = null;
            var aliases = keyStore.aliases();
            while (aliases.hasMoreElements()) {
                String alias = aliases.nextElement();
                if (!keyStore.isKeyEntry(alias)) continue;
                if (certificate != null || !(keyStore.getCertificate(alias) instanceof X509Certificate leaf)) {
                    throw new IllegalArgumentException("The TLS key store must contain exactly one certificate identity");
                }
                if (!(keyStore.getKey(alias, password) instanceof java.security.PrivateKey)) {
                    throw new IllegalArgumentException("The TLS identity requires a private key");
                }
                leaf.checkValidity();
                certificate = leaf;
            }
            if (certificate == null) throw new IllegalArgumentException("The TLS key store has no certificate identity");
            KeyManagerFactory manager = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            manager.init(keyStore, password);
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(manager.getKeyManagers(), null, null);
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded()));
            return new TlsIdentity(context, digest);
        } finally {
            Arrays.fill(passwordBytes, (byte) 0);
            if (password != null) Arrays.fill(password, '\0');
        }
    }

    private static void requirePrivateFile(Path path, long maximum) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > maximum) {
            throw new IllegalArgumentException("TLS inputs must be bounded regular files without a symlink final component");
        }
        if (Files.getFileStore(path).supportsFileAttributeView("posix")) {
            Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS);
            if (permissions.contains(PosixFilePermission.GROUP_READ) || permissions.contains(PosixFilePermission.GROUP_WRITE)
                    || permissions.contains(PosixFilePermission.GROUP_EXECUTE) || permissions.contains(PosixFilePermission.OTHERS_READ)
                    || permissions.contains(PosixFilePermission.OTHERS_WRITE) || permissions.contains(PosixFilePermission.OTHERS_EXECUTE)) {
                throw new IllegalArgumentException("TLS files require owner-only permissions");
            }
        } else {
            AclFileAttributeView view = Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (view == null) throw new IllegalArgumentException("TLS files require POSIX permissions or an owner ACL");
            var owner = view.getOwner();
            Set<AclEntryPermission> sensitive = Set.of(AclEntryPermission.READ_DATA, AclEntryPermission.WRITE_DATA,
                    AclEntryPermission.APPEND_DATA, AclEntryPermission.WRITE_ACL, AclEntryPermission.WRITE_OWNER,
                    AclEntryPermission.DELETE);
            for (var entry : view.getAcl()) {
                if (entry.type() == AclEntryType.ALLOW && !entry.principal().equals(owner)
                        && entry.permissions().stream().anyMatch(sensitive::contains)) {
                    throw new IllegalArgumentException("TLS files require an owner-only ACL");
                }
            }
        }
    }

    private static final class TooLarge extends IOException { }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        if (server != null) server.stop(0);
        if (requests != null) requests.shutdownNow();
        if (deadlines != null) deadlines.shutdownNow();
    }
}
