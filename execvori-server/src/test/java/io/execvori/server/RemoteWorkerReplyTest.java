package io.execvori.server;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpPrincipal;
import io.execvori.control.remote.RemoteProtocol.Worker;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RemoteWorkerReplyTest {
    @Test void platformContextLoaderCannotRemoveRequiredProtocolTimeSupport() throws Exception {
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        try {
            thread.setContextClassLoader(ClassLoader.getPlatformClassLoader());
            var mapper = RemoteWorkerJson.createMapper();
            Instant created = Instant.parse("2026-12-01T00:00:00.123456789Z");
            Worker worker = new Worker(UUID.randomUUID(), "synthetic time fixture", created, null, null, null, List.of());
            var encoded = mapper.readTree(mapper.writeValueAsBytes(worker));
            assertEquals(created.toString(), encoded.path("createdAt").textValue());
            assertEquals(worker, mapper.treeToValue(encoded, Worker.class));
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    @Test void encodingFailureAfterDispatchReportsAnUnconfirmedOperation() throws Exception {
        Exchange exchange = new Exchange(false, false);
        new RemoteWorkerGateway.Reply(exchange).complete(new Object());
        assertEquals(1, exchange.headerAttempts);
        assertEquals(503, exchange.status);
        var error = RemoteWorkerJson.read(exchange.body.toByteArray());
        assertEquals("WORKER_OPERATION_UNCONFIRMED", error.path("code").textValue());
        assertFalse(error.toString().contains("InvalidDefinitionException"));
    }

    @Test void headerOrBodyFailureNeverStartsAnotherResponse() {
        for (boolean failHeaders : List.of(true, false)) {
            Exchange exchange = new Exchange(failHeaders, !failHeaders);
            assertDoesNotThrow(() -> new RemoteWorkerGateway.Reply(exchange).complete(Map.of("accepted", true)));
            assertEquals(1, exchange.headerAttempts, "A partially sent response cannot be replaced by an error response");
        }
    }

    private static final class Exchange extends HttpExchange {
        final Headers headers = new Headers();
        final ByteArrayOutputStream body = new ByteArrayOutputStream();
        final boolean failHeaders;
        final boolean failBody;
        int headerAttempts;
        int status = -1;

        Exchange(boolean failHeaders, boolean failBody) {
            this.failHeaders = failHeaders;
            this.failBody = failBody;
        }

        @Override public Headers getRequestHeaders() { return new Headers(); }
        @Override public Headers getResponseHeaders() { return headers; }
        @Override public URI getRequestURI() { return URI.create("/worker/v1/enroll"); }
        @Override public String getRequestMethod() { return "POST"; }
        @Override public HttpContext getHttpContext() { return null; }
        @Override public void close() { }
        @Override public InputStream getRequestBody() { return InputStream.nullInputStream(); }
        @Override public OutputStream getResponseBody() {
            return failBody ? new OutputStream() {
                @Override public void write(int value) throws IOException { throw new IOException("Synthetic closed response"); }
            } : body;
        }
        @Override public void sendResponseHeaders(int code, long length) throws IOException {
            headerAttempts++;
            if (failHeaders) throw new IOException("Synthetic partial header write");
            status = code;
        }
        @Override public InetSocketAddress getRemoteAddress() { return new InetSocketAddress("127.0.0.1", 1); }
        @Override public int getResponseCode() { return status; }
        @Override public InetSocketAddress getLocalAddress() { return new InetSocketAddress("127.0.0.1", 2); }
        @Override public String getProtocol() { return "HTTP/1.1"; }
        @Override public Object getAttribute(String name) { return null; }
        @Override public void setAttribute(String name, Object value) { }
        @Override public void setStreams(InputStream input, OutputStream output) { }
        @Override public HttpPrincipal getPrincipal() { return null; }
    }
}
