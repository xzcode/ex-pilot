package io.execvori.control.engineering;

import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.RuntimeCleanupException;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** One connection and one HTTP/1.1 POST, with no HTTP client retry/redirect machinery. */
final class EngineeringHttp {
    record Result(int status, long responseBytes, String responseSha256) {
        boolean accepted() { return status >= 200 && status <= 299; }
        String summary() { return "HTTP status: " + status + "\nResponse bytes: " + responseBytes + "\nResponse SHA-256: " + responseSha256
                + "\nThe response body and headers are not retained. Acceptance does not establish remote job or deployment success."; }
    }

    static Result send(EngineeringCatalog.Http profile, String body, CancellationToken cancellation) {
        String token = "";
        if (!profile.tokenEnvironment().isEmpty()) {
            token = System.getenv(profile.tokenEnvironment());
            if (token == null || token.isBlank() || token.length() > 8192 || token.chars().anyMatch(c -> c < 33 || c > 126))
                throw new IllegalArgumentException("The dedicated integration token environment variable is unavailable or invalid");
        }
        Exchange exchange = new Exchange(profile, body, token);
        CompletableFuture<Result> outcome = new CompletableFuture<>();
        Thread worker = Thread.ofVirtual().name("engineering-http-once").start(() -> {
            try { outcome.complete(exchange.perform()); }
            catch (Throwable failure) { outcome.completeExceptionally(failure); }
        });
        boolean interrupted = false;
        try {
            while (true) {
                if (cancellation.isCancellationRequested() || Thread.currentThread().isInterrupted())
                    throw new CancellationException("Engineering HTTP was canceled; the remote outcome may be unknown");
                if (System.nanoTime() >= exchange.deadline) throw new IllegalArgumentException("Engineering HTTP exceeded its deadline; the remote outcome may be unknown");
                try { return outcome.get(20, TimeUnit.MILLISECONDS); }
                catch (TimeoutException waiting) { /* The controller closes the socket on cancellation or the total deadline. */ }
                catch (ExecutionException failed) {
                    throw new IllegalArgumentException("The single engineering HTTP exchange did not return a complete bounded response; its remote outcome may be unknown");
                }
            }
        } catch (InterruptedException signal) {
            interrupted = true; throw new CancellationException("Engineering HTTP was interrupted; the remote outcome may be unknown");
        } finally {
            // Mark cancellation synchronously so delayed DNS/handshake completion cannot send a late request.
            // Socket close itself can contend with TLS I/O; it shares a bounded cleanup budget with the worker.
            ListSockets sockets = exchange.stop();
            Thread closer = Thread.ofVirtual().name("engineering-http-close").start(sockets::close);
            worker.interrupt(); interrupted |= Thread.interrupted();
            long cleanupDeadline = System.nanoTime() + Duration.ofSeconds(1).toNanos();
            for (Thread thread : java.util.List.of(worker, closer)) {
                while (thread.isAlive() && System.nanoTime() < cleanupDeadline) {
                    try { thread.join(Duration.ofNanos(Math.max(1, cleanupDeadline - System.nanoTime()))); }
                    catch (InterruptedException signal) { interrupted = true; }
                }
            }
            if (interrupted) Thread.currentThread().interrupt();
            if (worker.isAlive() || closer.isAlive()) throw new RuntimeCleanupException("Integration DNS/socket activity cleanup is unconfirmed; retain the workspace guard");
        }
    }

    private static final class Exchange {
        private final EngineeringCatalog.Http profile;
        private final String body;
        private final String token;
        private final long deadline;
        private Socket active;
        private Socket transport;
        private boolean stopped;

        Exchange(EngineeringCatalog.Http profile, String body, String token) {
            this.profile = profile; this.body = body; this.token = token;
            deadline = System.nanoTime() + Duration.ofSeconds(profile.timeoutSeconds()).toNanos();
        }

        Result perform() throws IOException {
            java.net.URI endpoint = java.net.URI.create(profile.endpoint().toASCIIString());
            String host = endpoint.getHost();
            if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
            boolean tls = "https".equals(profile.endpoint().getScheme());
            int port = profile.endpoint().getPort() == -1 ? (tls ? 443 : 80) : profile.endpoint().getPort();
            Socket socket = new Socket(); register(socket);
            // There is deliberately no reconnect loop, address failover loop, redirect, authentication retry or proxy.
            socket.connect(new InetSocketAddress(host, port), remainingMillis()); check();
            if (tls) {
                SSLSocket secure = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(socket, host, port, true);
                SSLParameters parameters = secure.getSSLParameters();
                parameters.setEndpointIdentificationAlgorithm("HTTPS"); parameters.setApplicationProtocols(new String[]{"http/1.1"});
                secure.setSSLParameters(parameters); register(secure); secure.setSoTimeout(remainingMillis()); secure.startHandshake();
                socket = secure;
            }
            check(); socket.setSoTimeout(remainingMillis());
            byte[] payload = body.getBytes(StandardCharsets.UTF_8);
            String authority = endpoint.getRawAuthority();
            String headers = "POST " + endpoint.getRawPath() + " HTTP/1.1\r\nHost: " + authority
                    + "\r\nContent-Type: application/json\r\nAccept: application/json\r\nConnection: close\r\nContent-Length: " + payload.length
                    + (token.isEmpty() ? "" : "\r\nAuthorization: Bearer " + token) + "\r\n\r\n";
            byte[] prefix = headers.getBytes(StandardCharsets.US_ASCII);
            byte[] request = new byte[prefix.length + payload.length];
            System.arraycopy(prefix, 0, request, 0, prefix.length); System.arraycopy(payload, 0, request, prefix.length, payload.length);
            check();
            // Exactly one application-level request write. A transport failure is returned, never retried.
            socket.getOutputStream().write(request); socket.getOutputStream().flush();
            java.util.Arrays.fill(request, (byte) 0);
            InputStream input = socket.getInputStream();
            int totalHeaderBytes = 0; int interim = 0; int status; Map<String, String> response;
            do {
                String statusLine = line(input, 4096); totalHeaderBytes += statusLine.length() + 2;
                if (!statusLine.matches("HTTP/1\\.[01] [1-5][0-9][0-9]( .*)?")) throw new IOException("Invalid HTTP status");
                status = Integer.parseInt(statusLine.substring(9, 12)); response = new TreeMap<>();
                while (true) {
                    String line = line(input, 8192); totalHeaderBytes += line.length() + 2;
                    if (totalHeaderBytes > 16384) throw new IOException("HTTP headers exceed limit");
                    if (line.isEmpty()) break;
                    int colon = line.indexOf(':'); if (colon < 1 || Character.isWhitespace(line.charAt(0))) throw new IOException("Invalid HTTP header");
                    String name = line.substring(0, colon).toLowerCase(Locale.ROOT);
                    if (!name.matches("[a-z0-9!#$%&'*+.^_`|~-]+")) throw new IOException("Invalid HTTP header name");
                    String value = line.substring(colon + 1).strip();
                    if ((name.equals("content-length") || name.equals("transfer-encoding")) && response.containsKey(name))
                        throw new IOException("Ambiguous HTTP body framing");
                    response.put(name, value);
                }
                if (status >= 100 && status < 200 && (++interim > 4 || status == 101)) throw new IOException("Unsupported interim HTTP response");
            } while (status < 200);
            MessageDigest digest = EngineeringCatalog.digest(); long consumed = 0;
            String length = response.get("content-length"), transfer = response.get("transfer-encoding");
            if (length != null && transfer != null) throw new IOException("Ambiguous HTTP body framing");
            if (status == 204 || status == 304) {
                if (transfer != null || (length != null && !length.equals("0"))) throw new IOException("Invalid body for empty response");
            } else if (transfer != null) {
                if (!transfer.equalsIgnoreCase("chunked")) throw new IOException("Unsupported transfer encoding");
                while (true) {
                    String chunk = line(input, 1024); int extension = chunk.indexOf(';'); if (extension >= 0) chunk = chunk.substring(0, extension);
                    if (!chunk.matches("[0-9a-fA-F]{1,8}")) throw new IOException("Invalid chunk size");
                    long count = Long.parseLong(chunk, 16);
                    if (count == 0) {
                        int trailers = 0; String trailer;
                        do { trailer = line(input, 8192); trailers += trailer.length() + 2; if (trailers > 16384) throw new IOException("HTTP trailers exceed limit"); } while (!trailer.isEmpty());
                        break;
                    }
                    consumed += readExactly(input, count, consumed, digest);
                    if (!line(input, 2).isEmpty()) throw new IOException("Invalid chunk terminator");
                }
            } else if (length != null) {
                if (!length.matches("[0-9]{1,10}")) throw new IOException("Invalid content length");
                consumed = readExactly(input, Long.parseLong(length), 0, digest);
            } else {
                byte[] buffer = new byte[4096]; int read;
                while (true) {
                    check(); read = input.read(buffer); if (read == -1) break;
                    if ((consumed += read) > profile.maxResponseBytes()) throw new IOException("HTTP response exceeds limit");
                    digest.update(buffer, 0, read);
                }
            }
            check();
            return new Result(status, consumed, java.util.HexFormat.of().formatHex(digest.digest()));
        }

        private long readExactly(InputStream input, long count, long consumed, MessageDigest digest) throws IOException {
            if (count < 0 || count > profile.maxResponseBytes() - consumed) throw new IOException("HTTP response exceeds limit");
            byte[] buffer = new byte[4096]; long remaining = count;
            while (remaining > 0) {
                check(); int read = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                if (read == -1) throw new EOFException("Incomplete HTTP response");
                digest.update(buffer, 0, read); remaining -= read;
            }
            return count;
        }

        private String line(InputStream input, int maximum) throws IOException {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            while (bytes.size() <= maximum) {
                check(); int next = input.read(); if (next == -1) throw new EOFException("Incomplete HTTP framing");
                if (next == '\r') { if (input.read() != '\n') throw new IOException("Invalid HTTP line ending"); return bytes.toString(StandardCharsets.US_ASCII); }
                if (next < 32 || next > 126) throw new IOException("Invalid HTTP control character");
                bytes.write(next);
            }
            throw new IOException("HTTP line exceeds limit");
        }

        private int remainingMillis() throws IOException {
            check(); return (int) Math.max(1, Math.min(Integer.MAX_VALUE, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())));
        }
        private synchronized void register(Socket socket) throws IOException {
            if (stopped) { socket.close(); throw new IOException("HTTP stopped"); }
            if (transport == null) transport = socket;
            active = socket;
        }
        private synchronized void check() throws IOException {
            if (stopped || System.nanoTime() >= deadline || Thread.currentThread().isInterrupted()) throw new IOException("HTTP deadline or cancellation");
        }
        synchronized ListSockets stop() {
            stopped = true; return new ListSockets(transport, active);
        }
    }

    private record ListSockets(Socket transport, Socket active) {
        void close() {
            // Closing the raw transport first unblocks a TLS read/write before wrapper shutdown.
            if (transport != null) try { transport.close(); } catch (IOException ignored) { }
            if (active != null && active != transport) try { active.close(); } catch (IOException ignored) { }
        }
    }
}
