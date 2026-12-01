package io.execvori.server.worker;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/** Pinned TLS, no redirects, bounded complete bodies and no default proxy forwarding. */
final class RemoteWorkerHttp implements AutoCloseable {
    static final int MAX_BYTES = 1_048_576;
    private final URI origin;
    private final HttpClient client;

    static final class Refused extends IOException {
        private final int status;
        Refused(int status) { super("Worker channel refused the request (HTTP " + status + ")"); this.status = status; }
        int status() { return status; }
    }

    /** Only an actual transport loss is retried; policy, TLS identity and protocol errors stop the Worker. */
    static final class TemporaryFailure extends IOException {
        TemporaryFailure(IOException cause) { super("The Worker channel response is unconfirmed", cause); }
    }
    private static final class ProtocolFailure extends IOException {
        ProtocolFailure(String reason) { super(reason); }
    }

    RemoteWorkerHttp(RemoteWorkerConfig config) throws GeneralSecurityException {
        origin = config.controller();
        HttpClient.Builder builder = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER).proxy(ProxySelector.of(null));
        if (origin.getScheme().equals("https")) {
            byte[] expected = HexFormat.of().parseHex(config.serverCertificateSha256());
            X509TrustManager trust = new X509TrustManager() {
                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                @Override public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                    throw new CertificateException("Client certificate validation is not used by this Worker");
                }
                @Override public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                    if (chain == null || chain.length == 0) throw new CertificateException("Server certificate is missing");
                    chain[0].checkValidity();
                    try {
                        byte[] actual = MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded());
                        if (!MessageDigest.isEqual(expected, actual)) throw new CertificateException("Server certificate fingerprint does not match");
                    } catch (java.security.NoSuchAlgorithmException impossible) {
                        throw new CertificateException("SHA-256 unavailable", impossible);
                    }
                }
            };
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, new TrustManager[]{trust}, null);
            SSLParameters parameters = new SSLParameters();
            parameters.setProtocols(new String[]{"TLSv1.3", "TLSv1.2"});
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            builder.sslContext(context).sslParameters(parameters);
        }
        client = builder.build();
    }

    JsonNode post(String action, Object body, String credential) throws IOException, InterruptedException {
        if (!List.of("enroll", "hello", "poll", "heartbeat", "frame").contains(action)) {
            throw new IllegalArgumentException("Unknown Worker action");
        }
        byte[] bytes = RemoteWorkerConfig.JSON.writeValueAsBytes(body);
        if (bytes.length > MAX_BYTES) throw new IOException("Worker request exceeds the protocol budget");
        HttpRequest.Builder request = HttpRequest.newBuilder(origin.resolve("/worker/v1/" + action))
                .timeout(Duration.ofSeconds(5)).header("Content-Type", "application/json")
                .header("Accept", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(bytes));
        if (credential != null) request.header("Authorization", "Bearer " + credential);
        HttpResponse<byte[]> response;
        try { response = completeResponse(request.build()); }
        catch (IOException error) {
            for (Throwable cause = error; cause != null; cause = cause.getCause()) {
                if (cause instanceof javax.net.ssl.SSLException || cause instanceof ProtocolFailure) {
                    throw new IOException("Worker TLS identity or protocol verification failed", error);
                }
            }
            throw new TemporaryFailure(error);
        }
        if (response.statusCode() == 429 || response.statusCode() == 503 || response.statusCode() == 500) {
            throw new TemporaryFailure(new Refused(response.statusCode()));
        }
        if (response.statusCode() != 200) throw new Refused(response.statusCode());
        List<String> types = response.headers().allValues("content-type");
        if (types.size() != 1 || !types.getFirst().matches("(?i)application/json(?:;\\s*charset=utf-8)?")) {
            throw new IOException("Worker channel returned an unexpected content type");
        }
        try { return RemoteWorkerConfig.JSON.readTree(response.body()); }
        catch (RuntimeException malformed) { throw new IOException("Worker channel returned invalid JSON", malformed); }
    }

    /** HttpRequest.timeout can finish when headers arrive on JDK 21. Enforce a separate deadline
     * on the completed body, and cancel both the exchange and its subscriber on timeout/interruption.
     */
    private HttpResponse<byte[]> completeResponse(HttpRequest request) throws IOException, InterruptedException {
        BoundedBody body = new BoundedBody();
        CompletableFuture<HttpResponse<byte[]>> exchange = client.sendAsync(request, ignored -> body);
        try {
            return exchange.get(5, TimeUnit.SECONDS);
        } catch (TimeoutException expired) {
            HttpTimeoutException error = new HttpTimeoutException("The complete Worker response exceeded its deadline");
            body.cancel(error);
            exchange.cancel(true);
            throw error;
        } catch (InterruptedException interrupted) {
            body.cancel(new IOException("Worker response interrupted"));
            exchange.cancel(true);
            throw interrupted;
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof IOException error) throw error;
            throw new IOException("The Worker response could not be completed", cause);
        }
    }

    /** Byte bound and backpressure are independent of the full-exchange timeout above. */
    private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private final java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        private final AtomicBoolean canceled = new AtomicBoolean();
        private volatile Flow.Subscription subscription;
        @Override public CompletionStage<byte[]> getBody() { return result; }
        @Override public void onSubscribe(Flow.Subscription value) {
            subscription = value;
            if (canceled.get()) value.cancel();
            else value.request(1);
        }
        @Override public void onNext(List<ByteBuffer> buffers) {
            if (result.isDone()) return;
            for (ByteBuffer buffer : buffers) {
                if (buffer.remaining() > MAX_BYTES - bytes.size()) {
                    cancel(new ProtocolFailure("Worker response exceeds the protocol budget"));
                    return;
                }
                byte[] part = new byte[buffer.remaining()];
                buffer.get(part);
                bytes.writeBytes(part);
            }
            subscription.request(1);
        }
        @Override public void onError(Throwable error) { result.completeExceptionally(error); }
        @Override public void onComplete() { result.complete(bytes.toByteArray()); }
        void cancel(IOException reason) {
            canceled.set(true);
            Flow.Subscription active = subscription;
            if (active != null) active.cancel();
            result.completeExceptionally(reason);
        }
    }

    @Override public void close() { client.shutdownNow(); }
}
