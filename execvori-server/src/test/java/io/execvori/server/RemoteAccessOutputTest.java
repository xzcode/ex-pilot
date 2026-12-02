package io.execvori.server;

import static org.junit.jupiter.api.Assertions.*;

import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RuntimeEvent;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RemoteAccessOutputTest {
    @Test void unicodeAndSseEnvelopeUseEncodedByteBoundsBeforePublication() throws Exception {
        String text = "汉字🙂";
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        assertEquals(10, bytes.length);
        assertArrayEquals(bytes, RemoteAccessOutput.text(text, bytes.length));
        assertThrows(IOException.class, () -> RemoteAccessOutput.text(text, bytes.length - 1));
        assertThrows(IOException.class, () -> RemoteAccessOutput.text("\ud800", 100));
        var value = Map.of("text", text);
        byte[] json = RemoteAccessJson.MAPPER.writeValueAsBytes(value);
        assertArrayEquals(json, RemoteAccessOutput.json(value, json.length));
        assertThrows(IOException.class, () -> RemoteAccessOutput.json(value, json.length - 1));
        var event = new RuntimeEvent(UUID.randomUUID(), UUID.randomUUID(), 1, Instant.now(), "fixture", 1,
                EventType.TEXT_DELTA, new EventPayload.TextDelta(text));
        byte[] frame = RemoteAccessOutput.frame(event, 1000);
        assertTrue(new String(frame, StandardCharsets.UTF_8).endsWith("\n\n"));
        assertArrayEquals(frame, RemoteAccessOutput.frame(event, frame.length));
        assertThrows(IOException.class, () -> RemoteAccessOutput.frame(event, frame.length - 1));
    }
}
