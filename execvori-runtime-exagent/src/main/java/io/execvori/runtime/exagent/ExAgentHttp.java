package io.execvori.runtime.exagent;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.execvori.runtime.spi.RuntimeCleanupException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;

/** Bounded JSON transport; never follows redirects, inherits a proxy, or retries a mutation. */
final class ExAgentHttp {
    static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(64)
                    .maxStringLength(8 * 1024 * 1024).maxNumberLength(32).build()).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final ExAgentOptions options;
    private final HttpClient http;

    ExAgentHttp(ExAgentOptions options) {
        this.options = options;
        http = HttpClient.newBuilder().connectTimeout(options.requestTimeout())
                .followRedirects(HttpClient.Redirect.NEVER).version(HttpClient.Version.HTTP_1_1)
                .proxy(new ProxySelector() {
                    @Override public List<Proxy> select(URI uri) { return List.of(Proxy.NO_PROXY); }
                    @Override public void connectFailed(URI uri, SocketAddress address, IOException error) { }
                }).build();
    }

    JsonNode request(String method, String path, JsonNode body, String token) {
        CompletableFuture<HttpResponse<byte[]>> exchange = null;
        try {
            var builder = HttpRequest.newBuilder(options.endpoint().resolve(path)).timeout(options.requestTimeout())
                    .header("Authorization", "Bearer " + token).header("Accept", "application/json");
            if (body == null) builder.method(method, HttpRequest.BodyPublishers.noBody());
            else builder.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body), StandardCharsets.UTF_8));
            exchange = http.sendAsync(builder.build(), ignored -> new LimitedBody(options.maxResponseBytes()));
            HttpResponse<byte[]> response = exchange.get(options.requestTimeout().toMillis(), TimeUnit.MILLISECONDS);
            if (response.statusCode() < 200 || response.statusCode() >= 300
                    || !response.headers().firstValue("Content-Type").orElse("").toLowerCase(java.util.Locale.ROOT)
                    .matches("application/json(?:\\s*;.*)?"))
                throw uncertain("EX Agent API rejected the request or returned an unsupported response");
            JsonNode parsed = JSON.readTree(response.body());
            if (parsed == null || !parsed.isObject()) throw uncertain("EX Agent API returned an invalid JSON object");
            return parsed;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw uncertain("EX Agent API supervision was interrupted; inspect the retained service session");
        } catch (RuntimeCleanupException failure) {
            throw failure;
        } catch (Exception failure) {
            // Transport diagnostics must never copy response bodies, request credentials or private prompts.
            throw uncertain("EX Agent API outcome is unconfirmed; the request was not retried");
        } finally {
            if (exchange != null && !exchange.isDone()) exchange.cancel(true);
        }
    }

    void shutdown() { http.shutdown(); }

    static RuntimeCleanupException uncertain(String message) { return new RuntimeCleanupException(message); }

    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final int limit;
        private final ByteArrayOutputStream output = new ByteArrayOutputStream();
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private Flow.Subscription subscription;
        LimitedBody(int limit) { this.limit = limit; }
        @Override public CompletionStage<byte[]> getBody() { return result; }
        @Override public void onSubscribe(Flow.Subscription next) {
            if (subscription != null) { next.cancel(); return; }
            subscription = next;
            result.whenComplete((bytes, error) -> { if (error != null) next.cancel(); });
            next.request(1);
        }
        @Override public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                int size = buffer.remaining();
                if (size > limit - output.size()) {
                    subscription.cancel();
                    result.completeExceptionally(new IOException("EX Agent response exceeded its bound"));
                    return;
                }
                byte[] bytes = new byte[size];
                buffer.get(bytes);
                output.writeBytes(bytes);
            }
            subscription.request(1);
        }
        @Override public void onError(Throwable failure) { result.completeExceptionally(failure); }
        @Override public void onComplete() { result.complete(output.toByteArray()); }
    }
}
