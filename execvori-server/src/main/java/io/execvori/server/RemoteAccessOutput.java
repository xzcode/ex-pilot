package io.execvori.server;

import io.execvori.runtime.spi.RuntimeEvent;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/** Bound encoded bytes while preparing a response, before headers or a partial SSE frame are written. */
final class RemoteAccessOutput {
    private RemoteAccessOutput() { }

    static byte[] json(Object value, int limit) throws IOException {
        BoundedBytes bytes = new BoundedBytes(limit);
        RemoteAccessJson.MAPPER.writeValue(bytes, value);
        return bytes.result();
    }

    static byte[] text(String value, int limit) throws IOException {
        BoundedBytes bytes = new BoundedBytes(limit);
        var encoder = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try (var writer = new OutputStreamWriter(bytes, encoder)) { writer.write(value); }
        return bytes.result();
    }

    static byte[] frame(RuntimeEvent event, int limit) throws IOException {
        byte[] prefix = ("id: " + event.sequence() + "\nevent: " + event.type().name() + "\ndata: ").getBytes(StandardCharsets.US_ASCII);
        BoundedBytes bytes = new BoundedBytes(limit);
        bytes.write(prefix);
        // Jackson closes its target after writing. The bounded memory stream deliberately has no external resources.
        RemoteAccessJson.MAPPER.writeValue(bytes, event);
        bytes.write('\n'); bytes.write('\n');
        return bytes.result();
    }

    private static final class BoundedBytes extends OutputStream {
        private final int limit;
        private final ByteArrayOutputStream output;
        private int count;
        BoundedBytes(int limit) {
            if (limit < 1) throw new IllegalArgumentException("An output byte limit is required");
            this.limit = limit;
            this.output = new ByteArrayOutputStream(Math.min(8192, limit));
        }
        @Override public void write(int value) throws IOException {
            require(1); output.write(value); count++;
        }
        @Override public void write(byte[] bytes, int offset, int length) throws IOException {
            require(length); output.write(bytes, offset, length); count += length;
        }
        private void require(int length) throws IOException {
            if (length < 0 || length > limit - count) throw new IOException("Response exceeds its encoded byte limit");
        }
        byte[] result() { return output.toByteArray(); }
    }
}
