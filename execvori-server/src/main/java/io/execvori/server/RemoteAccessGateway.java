package io.execvori.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import io.execvori.control.access.RemoteAccessException;
import io.execvori.control.access.RemoteAccessProtocol.Device;
import io.execvori.control.access.RemoteAccessService;
import io.execvori.control.RuntimeUnavailableException;
import io.execvori.control.WorkspaceAuthorizationException;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreException;
import io.execvori.control.store.StoreNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A separate human-device HTTPS surface. Every protected operation calls its scoped service directly. */
public final class RemoteAccessGateway implements AutoCloseable {
    static final String COOKIE = "__Host-Execvori-Session";
    private static final int RESPONSE_LIMIT = 4 * 1024 * 1024;
    private static final int STREAMS = 8;
    private static final String PREFIX = "/api/v1";
    private static final String UUID_PATTERN = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    private static final Pattern SESSION = Pattern.compile("/sessions/(" + UUID_PATTERN + ")");
    private static final Pattern RUN = Pattern.compile("/runs/(" + UUID_PATTERN + ")(?:/(cancel|events|events/stream|approvals|artifacts|conversation-context|follow-up-context|follow-up))?");
    private static final Pattern TASK_RECEIPT = Pattern.compile("/tasks/receipts/(" + UUID_PATTERN + ")");
    private static final Pattern ARTIFACT = Pattern.compile("/runs/(" + UUID_PATTERN + ")/artifacts/(" + UUID_PATTERN + ")/content");
    private static final Pattern DECISION = Pattern.compile("/approvals/(" + UUID_PATTERN + ")/decision");
    private static final Pattern STATIC = Pattern.compile("/assets/[A-Za-z0-9][A-Za-z0-9_.-]{0,180}\\.(?:js|css|png|svg|woff2?|ico)");
    private static final String CSP = "default-src 'self'; script-src 'self'; style-src 'self'; "
            + "img-src 'self' data:; connect-src 'self'; object-src 'none'; base-uri 'none'; "
            + "frame-ancestors 'none'; form-action 'self'";
    private final RemoteAccessService access;
    private final RemoteAccessProperties settings;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Map<UUID, Integer> deviceStreams = new HashMap<>();
    private int activeStreams;
    private HttpsServer server;
    private ThreadPoolExecutor requests;
    private ScheduledExecutorService deadlines;
    private String certificateSha256;

    public RemoteAccessGateway(RemoteAccessService access, RemoteAccessProperties settings) {
        this.access = Objects.requireNonNull(access);
        this.settings = Objects.requireNonNull(settings);
        if (!settings.enabled()) return;
        RemoteWorkerGateway.configureHttpLimits();
        try {
            var identity = RemoteAccessTls.load(settings);
            certificateSha256 = identity.certificateSha256();
            server = HttpsServer.create(new InetSocketAddress(settings.bindAddress(), settings.port()), 64);
            server.setHttpsConfigurator(new HttpsConfigurator(identity.context()) {
                @Override public void configure(HttpsParameters parameters) {
                    var tls = getSSLContext().getDefaultSSLParameters();
                    tls.setProtocols(new String[] {"TLSv1.3", "TLSv1.2"});
                    tls.setNeedClientAuth(false);
                    parameters.setSSLParameters(tls);
                }
            });
            requests = new ThreadPoolExecutor(16, 16, 0, TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(48), Thread.ofPlatform().daemon(true).name("human-http-", 0).factory(),
                    new ThreadPoolExecutor.AbortPolicy());
            deadlines = Executors.newSingleThreadScheduledExecutor(
                    Thread.ofPlatform().daemon(true).name("human-http-deadline").factory());
            server.setExecutor(requests);
            server.createContext("/", this::handle);
            server.start();
        } catch (Exception unavailable) {
            close();
            throw new IllegalStateException("Human HTTPS access could not start; verify its origin, bind address and private TLS identity", unavailable);
        }
    }

    public record Status(boolean enabled, boolean listening, String address, int port, boolean tls,
                         String origin, String certificateSha256) { }

    public Status status() {
        boolean listening = server != null && !closed.get();
        return new Status(settings.enabled(), listening, settings.address(), settings.port(), settings.enabled(),
                settings.origin(), certificateSha256);
    }

    private void handle(HttpExchange exchange) throws IOException {
        var deadline = deadlines.schedule(exchange::close, 10, TimeUnit.SECONDS);
        Reply reply = new Reply(exchange);
        try {
            String path = exchange.getRequestURI().getRawPath();
            if (path == null || path.length() > 512 || path.contains("%") || path.contains("..") || path.contains("\\")) {
                throw new Rejected(404, "NOT_FOUND", "The requested resource does not exist");
            }
            boolean api = path.startsWith(PREFIX + "/");
            validateHeaders(exchange, api);
            if (!api) {
                staticFile(exchange, reply, path);
                return;
            }
            String route = path.substring(PREFIX.length());
            String method = exchange.getRequestMethod();
            if (!method.equals("GET") && !method.equals("POST")) {
                throw new Rejected(405, "METHOD_NOT_ALLOWED", "This method is unavailable");
            }
            if (method.equals("GET")) requireNoBody(exchange);
            if (route.equals("/access/session") && method.equals("GET")) {
                query(exchange.getRequestURI(), Set.of());
                try {
                    String credential = cookie(exchange.getRequestHeaders());
                    if (credential == null) reply.json(Map.of("mode", "remote", "authenticated", false));
                    else reply.json(session(credential));
                }
                catch (RemoteAccessException invalid) {
                    if (invalid.status() != 401) throw invalid;
                    reply.cookie(expiredCookie());
                    reply.json(Map.of("mode", "remote", "authenticated", false));
                } catch (Rejected invalid) {
                    if (invalid.status != 401) throw invalid;
                    reply.cookie(expiredCookie());
                    reply.json(Map.of("mode", "remote", "authenticated", false));
                }
                return;
            }
            if (route.equals("/access/pair") && method.equals("POST")) {
                query(exchange.getRequestURI(), Set.of());
                requireMutation(exchange, null, false);
                String old = cookie(exchange.getRequestHeaders());
                if (old != null) {
                    try {
                        access.authenticate(old);
                        throw new Rejected(409, "ALREADY_PAIRED", "Sign out before pairing another device identity");
                    } catch (RemoteAccessException invalid) { if (invalid.status() != 401) throw invalid; }
                }
                JsonNode body = body(exchange);
                RemoteAccessJson.object(body, Set.of("token"));
                var enrollment = access.pair(RemoteAccessJson.text(body, "token", 128));
                long seconds = Math.max(0, Duration.between(Instant.now(), enrollment.device().expiresAt()).getSeconds());
                reply.cookie(COOKIE + "=" + enrollment.credential() + "; Secure; HttpOnly; SameSite=Strict; Path=/; Max-Age=" + seconds);
                reply.json(session(enrollment.device(), enrollment.csrfToken()));
                return;
            }
            String credential = requiredCookie(exchange.getRequestHeaders());
            access.authenticate(credential);
            if (method.equals("POST")) requireMutation(exchange, credential, true);
            if (route.equals("/access/logout") && method.equals("POST")) {
                query(exchange.getRequestURI(), Set.of());
                RemoteAccessJson.object(body(exchange), Set.of());
                access.logout(credential);
                reply.cookie(expiredCookie());
                reply.json(Map.of("mode", "remote", "authenticated", false));
                return;
            }
            if (method.equals("GET") && route.equals("/projects")) {
                var q = query(exchange.getRequestURI(), Set.of("limit", "offset"));
                reply.json(access.projects(credential, limit(q), offset(q))); return;
            }
            if (method.equals("GET") && route.equals("/sessions")) {
                var q = query(exchange.getRequestURI(), Set.of("projectId", "limit", "offset"));
                reply.json(access.sessions(credential, id(q, "projectId"), limit(q), offset(q))); return;
            }
            if (method.equals("GET") && route.equals("/runs")) {
                var q = query(exchange.getRequestURI(), Set.of("sessionId", "limit", "offset"));
                reply.json(access.runs(credential, id(q, "sessionId"), limit(q), offset(q))); return;
            }
            if (method.equals("POST") && route.equals("/tasks")) {
                query(exchange.getRequestURI(), Set.of());
                JsonNode body = body(exchange, RemoteAccessJson.TASK_BODY_LIMIT);
                RemoteAccessJson.object(body, Set.of("sessionId", "prompt", "requestId"));
                reply.json(access.startTask(credential,
                        RemoteAccessJson.uuid(RemoteAccessJson.text(body, "sessionId", 36)),
                        RemoteAccessJson.text(body, "prompt", 16_384),
                        RemoteAccessJson.uuid(RemoteAccessJson.text(body, "requestId", 36)))); return;
            }
            Matcher match = TASK_RECEIPT.matcher(route);
            if (method.equals("GET") && match.matches()) {
                var q = query(exchange.getRequestURI(), Set.of("operation", "targetId"));
                reply.json(access.taskReceipt(credential, q.get("operation"), id(q, "targetId"),
                        RemoteAccessJson.uuid(match.group(1)))); return;
            }
            match = SESSION.matcher(route);
            if (method.equals("GET") && match.matches()) {
                query(exchange.getRequestURI(), Set.of());
                reply.json(access.session(credential, RemoteAccessJson.uuid(match.group(1)))); return;
            }
            match = ARTIFACT.matcher(route);
            if (method.equals("GET") && match.matches()) {
                query(exchange.getRequestURI(), Set.of());
                reply.text(access.artifactContent(credential, RemoteAccessJson.uuid(match.group(1)),
                        RemoteAccessJson.uuid(match.group(2)))); return;
            }
            match = DECISION.matcher(route);
            if (method.equals("POST") && match.matches()) {
                query(exchange.getRequestURI(), Set.of());
                JsonNode body = body(exchange);
                RemoteAccessJson.object(body, Set.of("approved"));
                reply.json(access.decide(credential, RemoteAccessJson.uuid(match.group(1)),
                        RemoteAccessJson.flag(body, "approved"))); return;
            }
            match = RUN.matcher(route);
            if (match.matches()) {
                UUID runId = RemoteAccessJson.uuid(match.group(1));
                String suffix = match.group(2);
                if (method.equals("GET")) {
                    if (suffix == null) {
                        query(exchange.getRequestURI(), Set.of()); reply.json(access.run(credential, runId)); return;
                    }
                    if (suffix.equals("events") || suffix.equals("events/stream")) {
                        var q = query(exchange.getRequestURI(), suffix.equals("events") ? Set.of("after", "limit") : Set.of("after"));
                        long after = number(q, "after", 0, Long.MAX_VALUE);
                        if (suffix.equals("events")) reply.json(access.events(credential, runId, after, limit(q)));
                        else stream(exchange, reply, credential, runId, after);
                        return;
                    }
                    query(exchange.getRequestURI(), Set.of());
                    if (suffix.equals("approvals")) { reply.json(access.approvals(credential, runId)); return; }
                    if (suffix.equals("artifacts")) { reply.json(access.artifacts(credential, runId)); return; }
                    if (suffix.equals("conversation-context")) { reply.json(access.conversationContext(credential, runId)); return; }
                    if (suffix.equals("follow-up-context")) { reply.json(access.followUpContext(credential, runId)); return; }
                } else if ("cancel".equals(suffix)) {
                    query(exchange.getRequestURI(), Set.of());
                    RemoteAccessJson.object(body(exchange), Set.of());
                    reply.json(access.cancel(credential, runId)); return;
                } else if ("follow-up".equals(suffix)) {
                    query(exchange.getRequestURI(), Set.of());
                    JsonNode body = body(exchange, RemoteAccessJson.TASK_BODY_LIMIT);
                    RemoteAccessJson.object(body, Set.of("prompt", "contextSha256", "requestId"));
                    reply.json(access.followUpTask(credential, runId, RemoteAccessJson.text(body, "prompt", 16_384),
                            RemoteAccessJson.text(body, "contextSha256", 64),
                            RemoteAccessJson.uuid(RemoteAccessJson.text(body, "requestId", 36)))); return;
                }
            }
            throw new Rejected(404, "NOT_FOUND", "The requested resource does not exist");
        } catch (RemoteAccessException rejected) {
            reply.reject(rejected.status(), rejected.code(), rejected.getMessage());
        } catch (Rejected rejected) {
            reply.reject(rejected.status, rejected.code, rejected.getMessage());
        } catch (StoreNotFoundException missing) {
            reply.reject(404, "NOT_FOUND", "The requested resource does not exist");
        } catch (StoreConflictException conflict) {
            reply.reject(409, "CONFLICT", "The action conflicts with the resource's current state");
        } catch (WorkspaceAuthorizationException invalid) {
            reply.reject(403, "REMOTE_WORKSPACE_AUTHORIZATION_REQUIRED", "The local operator must authorize the current project workspace");
        } catch (RuntimeUnavailableException unavailable) {
            reply.reject(409, "RUNTIME_UNAVAILABLE", "The session's configured runtime is currently unavailable");
        } catch (IllegalArgumentException invalid) {
            reply.reject(400, "INVALID_REQUEST", "A valid bounded request is required");
        } catch (StoreException unavailable) {
            reply.reject(503, "OPERATION_UNCONFIRMED", "The operation has an unconfirmed outcome; refresh its current state");
        } catch (IOException | RuntimeException unavailable) {
            reply.reject(503, "OPERATION_UNCONFIRMED", "The operation has an unconfirmed outcome; refresh its current state");
        } finally {
            deadline.cancel(false);
            exchange.close();
        }
    }

    private void validateHeaders(HttpExchange exchange, boolean api) {
        Headers headers = exchange.getRequestHeaders();
        if (!settings.authority().equals(single(headers, "Host"))) {
            throw new Rejected(403, "ORIGIN_FORBIDDEN", "The configured HTTPS origin is required");
        }
        if (headers.containsKey("Authorization") || headers.containsKey("X-Execvori-Token")
                || headers.containsKey("X-Execvori-Browser") || headers.containsKey("Forwarded")
                || headers.keySet().stream().anyMatch(name -> name.regionMatches(true, 0, "X-Forwarded-", 0, 12))) {
            throw new Rejected(403, "AUTHORITY_FORBIDDEN", "Use this listener's browser device session");
        }
        if (headers.containsKey("Origin") && !settings.origin().equals(single(headers, "Origin"))) {
            throw new Rejected(403, "ORIGIN_FORBIDDEN", "The configured HTTPS origin is required");
        }
        String site = single(headers, "Sec-Fetch-Site");
        String destination = single(headers, "Sec-Fetch-Dest");
        String mode = single(headers, "Sec-Fetch-Mode");
        if (api) {
            if (!"same-origin".equals(site) || (destination != null && !destination.equals("empty"))
                    || (mode != null && !Set.of("cors", "same-origin").contains(mode))) {
                throw new Rejected(403, "ORIGIN_FORBIDDEN", "API access requires a same-origin browser request");
            }
        } else if (headers.containsKey("Sec-Fetch-Site") && site == null) {
            throw new Rejected(403, "ORIGIN_FORBIDDEN", "Ambiguous browser metadata is forbidden");
        }
        for (String field : List.of("Sec-Fetch-Dest", "Sec-Fetch-Mode", "X-Execvori-Remote", "X-Execvori-CSRF")) {
            if (headers.containsKey(field) && single(headers, field) == null) {
                throw new Rejected(403, "ORIGIN_FORBIDDEN", "Ambiguous browser metadata is forbidden");
            }
        }
    }

    private void requireMutation(HttpExchange exchange, String credential, boolean csrf) {
        Headers headers = exchange.getRequestHeaders();
        if (!settings.origin().equals(single(headers, "Origin")) || !"same-origin".equals(single(headers, "Sec-Fetch-Site"))
                || !"1".equals(single(headers, "X-Execvori-Remote"))) {
            throw new Rejected(403, "CSRF_FORBIDDEN", "A current same-origin browser action is required");
        }
        if (csrf) {
            String supplied = single(headers, "X-Execvori-CSRF");
            String expected = access.csrfToken(credential);
            if (supplied == null || supplied.length() != expected.length()
                    || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII), supplied.getBytes(StandardCharsets.UTF_8))) {
                throw new Rejected(403, "CSRF_FORBIDDEN", "A current same-origin browser action is required");
            }
        }
    }

    private Map<String, Object> session(String credential) {
        Device device = access.authenticate(credential);
        return session(device, access.csrfToken(credential));
    }

    private static Map<String, Object> session(Device device, String csrf) {
        return Map.of("mode", "remote", "authenticated", true, "device", device,
                "csrfToken", csrf, "expiresAt", device.expiresAt());
    }

    private static String single(Headers headers, String name) {
        List<String> values = headers.get(name);
        return values != null && values.size() == 1 ? values.getFirst() : null;
    }

    private static String requiredCookie(Headers headers) {
        String value = cookie(headers);
        if (value == null) throw new Rejected(401, "SESSION_INVALID", "Pair this browser with a current device invitation");
        return value;
    }

    private static String cookie(Headers headers) {
        if (!headers.containsKey("Cookie")) return null;
        String raw = single(headers, "Cookie");
        if (raw == null || raw.length() > 4096) throw new Rejected(401, "SESSION_INVALID", "A valid device session is required");
        String found = null;
        for (String item : raw.split(";", -1)) {
            String[] pair = item.strip().split("=", 2);
            if (pair.length != 2 || pair[0].isBlank()) throw new Rejected(401, "SESSION_INVALID", "A valid device session is required");
            if (!pair[0].equals(COOKIE)) continue;
            if (found != null || !pair[1].matches("[A-Za-z0-9_-]{43}")) {
                throw new Rejected(401, "SESSION_INVALID", "A valid device session is required");
            }
            found = pair[1];
        }
        return found;
    }

    private static String expiredCookie() {
        return COOKIE + "=; Secure; HttpOnly; SameSite=Strict; Path=/; Max-Age=0";
    }

    private static Map<String, String> query(URI uri, Set<String> allowed) {
        String raw = uri.getRawQuery();
        if (raw == null) return Map.of();
        if (raw.isEmpty() || raw.length() > 2048) throw new IllegalArgumentException("Invalid query");
        Map<String, String> result = new LinkedHashMap<>();
        for (String item : raw.split("&", -1)) {
            String[] pair = item.split("=", -1);
            if (pair.length != 2 || !allowed.contains(pair[0]) || !pair[1].matches("[A-Za-z0-9-]{1,100}")
                    || result.putIfAbsent(pair[0], pair[1]) != null) throw new IllegalArgumentException("Invalid query");
        }
        return Map.copyOf(result);
    }

    private static long number(Map<String, String> query, String name, long fallback, long maximum) {
        String raw = query.get(name);
        if (raw == null) return fallback;
        if (!raw.matches("[0-9]{1,19}")) throw new IllegalArgumentException("Invalid page number");
        try {
            long value = Long.parseLong(raw);
            if (value < 0 || value > maximum) throw new IllegalArgumentException("Invalid page number");
            return value;
        } catch (NumberFormatException invalid) { throw new IllegalArgumentException("Invalid page number"); }
    }
    private static int limit(Map<String, String> q) {
        int limit = Math.toIntExact(number(q, "limit", 100, 1000));
        if (limit == 0) throw new IllegalArgumentException("Invalid page limit");
        return limit;
    }
    private static long offset(Map<String, String> q) { return number(q, "offset", 0, Long.MAX_VALUE); }
    private static UUID id(Map<String, String> q, String name) {
        String value = q.get(name);
        if (value == null) throw new IllegalArgumentException("A scope identifier is required");
        return RemoteAccessJson.uuid(value);
    }

    private static void requireNoBody(HttpExchange exchange) {
        String length = single(exchange.getRequestHeaders(), "Content-Length");
        if (exchange.getRequestHeaders().containsKey("Transfer-Encoding")
                || (exchange.getRequestHeaders().containsKey("Content-Length") && !"0".equals(length))) {
            throw new IllegalArgumentException("GET requests cannot contain a body");
        }
    }

    private static JsonNode body(HttpExchange exchange) throws IOException {
        return body(exchange, RemoteAccessJson.BODY_LIMIT);
    }

    private static JsonNode body(HttpExchange exchange, int maximumBytes) throws IOException {
        Headers headers = exchange.getRequestHeaders();
        String type = single(headers, "Content-Type");
        if (type == null || !type.matches("(?i)application/json(?:\\s*;\\s*charset=utf-8)?")) {
            throw new Rejected(415, "UNSUPPORTED_MEDIA_TYPE", "Use application/json with UTF-8");
        }
        if (headers.containsKey("Content-Encoding")) throw new Rejected(415, "UNSUPPORTED_MEDIA_TYPE", "Encoded bodies are unavailable");
        String length = single(headers, "Content-Length");
        if (headers.containsKey("Content-Length")) {
            if (length == null || !length.matches("[0-9]{1,19}") || headers.containsKey("Transfer-Encoding")) {
                throw new IllegalArgumentException("Invalid body length");
            }
            try {
                if (Long.parseLong(length) > maximumBytes) throw new Rejected(413, "REQUEST_TOO_LARGE", "The request body exceeds its limit");
            } catch (NumberFormatException invalid) { throw new IllegalArgumentException("Invalid body length"); }
        }
        byte[] bytes = exchange.getRequestBody().readNBytes(maximumBytes + 1);
        if (bytes.length > maximumBytes) throw new Rejected(413, "REQUEST_TOO_LARGE", "The request body exceeds its limit");
        return RemoteAccessJson.read(bytes, maximumBytes);
    }

    private void staticFile(HttpExchange exchange, Reply reply, String path) throws IOException {
        if (!"GET".equals(exchange.getRequestMethod())) throw new Rejected(405, "METHOD_NOT_ALLOWED", "Static resources use GET");
        query(exchange.getRequestURI(), Set.of());
        requireNoBody(exchange);
        String resource;
        String type;
        if (path.equals("/") || path.equals("/index.html")) { resource = "index.html"; type = "text/html;charset=UTF-8"; }
        else if (path.equals("/third-party-licenses.md")) { resource = "third-party-licenses.md"; type = "text/plain;charset=UTF-8"; }
        else if (STATIC.matcher(path).matches()) {
            resource = path.substring(1);
            type = path.endsWith(".js") ? "text/javascript;charset=UTF-8" : path.endsWith(".css") ? "text/css;charset=UTF-8"
                    : path.endsWith(".svg") ? "image/svg+xml" : path.endsWith(".png") ? "image/png"
                    : path.endsWith(".ico") ? "image/x-icon" : path.endsWith(".woff2") ? "font/woff2" : "font/woff";
        } else throw new Rejected(404, "NOT_FOUND", "The requested resource does not exist");
        try (InputStream input = RemoteAccessGateway.class.getResourceAsStream("/static/" + resource)) {
            if (input == null) throw new Rejected(404, "NOT_FOUND", "The requested resource does not exist");
            byte[] bytes = input.readNBytes(RESPONSE_LIMIT + 1);
            reply.bytes(200, type, bytes);
        }
    }

    private void stream(HttpExchange exchange, Reply reply, String credential, UUID runId, long after) throws IOException {
        String last = single(exchange.getRequestHeaders(), "Last-Event-ID");
        if (exchange.getRequestHeaders().containsKey("Last-Event-ID")) {
            if (last == null || !last.matches("[0-9]{1,19}")) throw new IllegalArgumentException("Invalid event cursor");
            after = Math.max(after, Long.parseLong(last));
        }
        Device device = access.authenticate(credential);
        // Check project scope before committing an SSE response or reserving capacity.
        var page = access.events(credential, runId, after, 32);
        synchronized (deviceStreams) {
            if (activeStreams >= STREAMS || deviceStreams.getOrDefault(device.id(), 0) >= 2) {
                throw new Rejected(429, "STREAM_LIMIT", "Too many live event streams; close another view and retry");
            }
            activeStreams++;
            deviceStreams.merge(device.id(), 1, Integer::sum);
        }
        try {
            reply.startStream();
            var output = exchange.getResponseBody();
            output.write(": connected\nretry: 1000\n\n".getBytes(StandardCharsets.UTF_8));
            output.flush();
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            long cursor = after;
            while (!closed.get()) {
                for (var event : page.events()) {
                    output.write(RemoteAccessOutput.frame(event, RESPONSE_LIMIT));
                    cursor = event.sequence();
                }
                if (page.terminal() && cursor >= page.lastSequence()) {
                    output.write(("event: stream-complete\ndata: {\"terminal\":true,\"lastSequence\":" + page.lastSequence() + "}\n\n").getBytes(StandardCharsets.UTF_8));
                    output.flush();
                    return;
                }
                output.write(": heartbeat\n\n".getBytes(StandardCharsets.UTF_8));
                output.flush();
                if (System.nanoTime() >= end) return;
                try { Thread.sleep(125); }
                catch (InterruptedException stopped) { Thread.currentThread().interrupt(); return; }
                try { page = access.events(credential, runId, cursor, 32); }
                catch (RemoteAccessException invalid) {
                    output.write("event: access-ended\ndata: {\"code\":\"SESSION_INVALID\"}\n\n".getBytes(StandardCharsets.UTF_8));
                    output.flush();
                    return;
                }
            }
        } finally {
            synchronized (deviceStreams) {
                activeStreams--;
                deviceStreams.computeIfPresent(device.id(), (id, count) -> count == 1 ? null : count - 1);
            }
        }
    }

    private static final class Rejected extends RuntimeException {
        final int status;
        final String code;
        Rejected(int status, String code, String message) { super(message); this.status = status; this.code = code; }
    }

    private static final class Reply {
        private final HttpExchange exchange;
        private boolean started;
        private String cookie;
        Reply(HttpExchange exchange) {
            this.exchange = exchange;
            Headers headers = exchange.getResponseHeaders();
            headers.set("Cache-Control", "no-store");
            headers.set("X-Content-Type-Options", "nosniff");
            headers.set("X-Frame-Options", "DENY");
            headers.set("Referrer-Policy", "no-referrer");
            headers.set("Content-Security-Policy", CSP);
            headers.set("Permissions-Policy", "camera=(), microphone=(), geolocation=()");
            headers.set("Connection", "close");
        }
        void cookie(String value) { cookie = value; }
        void json(Object value) throws IOException { bytes(200, "application/json;charset=UTF-8", RemoteAccessOutput.json(value, RESPONSE_LIMIT)); }
        void text(String value) throws IOException { bytes(200, "text/plain;charset=UTF-8", RemoteAccessOutput.text(value, RESPONSE_LIMIT)); }
        void reject(int status, String code, String message) {
            if (started) return;
            cookie = null;
            try {
                discardBoundedRejectedBody();
                bytes(status, "application/json;charset=UTF-8", RemoteAccessOutput.json(new ApiError(code, message), RESPONSE_LIMIT));
            }
            catch (IOException | RuntimeException disconnected) { /* No second response after headers have started. */ }
        }
        private void discardBoundedRejectedBody() throws IOException {
            Headers headers = exchange.getRequestHeaders();
            if (headers.containsKey("Transfer-Encoding")) return;
            String raw = single(headers, "Content-Length");
            if (raw == null || !raw.matches("[0-9]{1,19}")) return;
            long length;
            try { length = Long.parseLong(raw); }
            catch (NumberFormatException invalid) { return; }
            int maximum = RemoteAccessJson.BODY_LIMIT;
            String path = exchange.getRequestURI().getRawPath();
            if ("POST".equals(exchange.getRequestMethod()) && path != null && path.startsWith(PREFIX)) {
                String route = path.substring(PREFIX.length());
                Matcher run = RUN.matcher(route);
                if (route.equals("/tasks") || (run.matches() && "follow-up".equals(run.group(2))))
                    maximum = RemoteAccessJson.TASK_BODY_LIMIT;
            }
            if (length > maximum) return;
            // Early TLS closure with unread incoming bytes can discard the rejection response.
            // Consume only a small, unambiguously framed remainder, without parsing or dispatching it.
            // The handler's absolute watchdog remains active while this read waits for a slow peer.
            exchange.getRequestBody().readNBytes((int) length);
        }
        void bytes(int status, String type, byte[] bytes) throws IOException {
            if (bytes.length > RESPONSE_LIMIT) throw new IOException("Response exceeds its bound");
            exchange.getResponseHeaders().set("Content-Type", type);
            if (cookie != null) exchange.getResponseHeaders().set("Set-Cookie", cookie);
            started = true;
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
        void startStream() throws IOException {
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream;charset=UTF-8");
            started = true;
            exchange.sendResponseHeaders(200, 0);
        }
    }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        if (server != null) server.stop(0);
        if (requests != null) requests.shutdownNow();
        if (deadlines != null) deadlines.shutdownNow();
    }
}
