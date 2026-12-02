package io.execvori.cli;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Small local HTTP client. Online commands never open the server's database. */
final class ControlClient implements AutoCloseable {
    static final URI DEFAULT_SERVER = URI.create("http://127.0.0.1:7820");
    private final URI server;
    private final HttpClient http;

    ControlClient(URI server) {
        this.server = validateServer(server.toString());
        http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    static URI validateServer(String value) {
        final URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("--server must be a valid loopback HTTP URL");
        }
        String host = uri.getHost();
        if (!"http".equalsIgnoreCase(uri.getScheme()) || host == null || uri.getUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null
                || (uri.getRawPath() != null && !uri.getRawPath().isEmpty() && !"/".equals(uri.getRawPath()))
                || uri.getPort() == 0 || uri.getPort() > 65535 || uri.getPort() < -1) {
            throw new IllegalArgumentException("--server must be loopback HTTP without credentials, path, query or fragment");
        }
        String literal = host.toLowerCase(Locale.ROOT);
        if (!literal.equals("localhost") && !literal.equals("::1") && !literal.equals("[::1]")
                && !literal.matches("127(?:\\.\\d{1,3}){3}")) {
            throw new IllegalArgumentException("--server supports only localhost and loopback IP addresses");
        }
        try {
            for (InetAddress address : InetAddress.getAllByName(host)) {
                if (!address.isLoopbackAddress()) {
                    throw new IllegalArgumentException("--server must resolve only to loopback addresses");
                }
            }
        } catch (IOException exception) {
            throw new IllegalArgumentException("--server loopback address could not be resolved");
        }
        return URI.create("http://" + uri.getRawAuthority());
    }

    int request(String method, String path, String json, PrintWriter out, PrintWriter err)
            throws IOException, InterruptedException {
        return request(method, path, json, false, out, err);
    }

    int request(String method, String path, String json, boolean rawText, PrintWriter out, PrintWriter err)
            throws IOException, InterruptedException {
        return request(method, path, json, rawText, null, out, err);
    }

    int request(String method, String path, String json, boolean rawText, String idempotencyKey,
                PrintWriter out, PrintWriter err) throws IOException, InterruptedException {
        // Capturing every worktree twice has a 120-second server observation budget.
        // Keep ordinary commands short while allowing that bounded operation to finish.
        Duration timeout = "POST".equals(method)
                && path.matches("/api/v1/workflows/[0-9a-f-]{36}/evidence")
                ? Duration.ofSeconds(150) : Duration.ofSeconds(30);
        HttpRequest.Builder request = HttpRequest.newBuilder(server.resolve(path))
                .timeout(timeout).header("Accept", rawText ? "text/plain, application/json;q=0.5" : "application/json");
        if (idempotencyKey != null) request.header("Idempotency-Key", idempotencyKey);
        if (json == null) {
            request.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            request.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
        }
        HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            err.println("HTTP " + response.statusCode() + ": " + response.body());
            return 1;
        }
        if (rawText) {
            out.print(response.body());
        } else {
            out.println(response.body());
        }
        return 0;
    }

    int watch(String path, PrintWriter out, PrintWriter err) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(server.resolve(path)).header("Accept", "text/event-stream")
                .GET().build();
        HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream body = response.body()) {
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                err.println("HTTP " + response.statusCode() + ": "
                        + new String(body.readAllBytes(), StandardCharsets.UTF_8));
                return 1;
            }
            // Waiting on the pump is interruptible; interruption closes the network stream in finally.
            var pump = Executors.newSingleThreadExecutor(Thread.ofVirtual().name("execvori-watch").factory());
            var reading = pump.submit(() -> {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        out.println(line);
                        out.flush();
                    }
                    return 0;
                }
            });
            try {
                return reading.get();
            } catch (ExecutionException exception) {
                throw new IOException("Event stream was interrupted before completion", exception.getCause());
            } finally {
                body.close();
                reading.cancel(true);
                pump.shutdownNow();
                pump.awaitTermination(5, TimeUnit.SECONDS);
            }
        }
    }

    @Override
    public void close() {
        http.shutdownNow();
    }
}
