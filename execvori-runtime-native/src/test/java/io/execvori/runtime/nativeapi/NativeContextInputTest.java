package io.execvori.runtime.nativeapi;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

class NativeContextInputTest {
    @Test
    void composedPromptBoundaryIsIdenticalForFreshInputAndRestoredCheckpoints() throws Exception {
        NativeOptions options = new NativeOptions(true, URI.create("http://127.0.0.1:1/chat"), "fixture", "", true,
                Duration.ofSeconds(3), Duration.ofSeconds(10), 4, 4, 1000, 128, 1048576, 1048576,
                16384, 1024, Duration.ofSeconds(3), Map.of(), 262144);
        String binding = "a".repeat(64);
        String prompt = "x".repeat(NativeContext.MAX_PROMPT_CHARS);
        NativeContext context = NativeContext.fresh(prompt, binding, options);
        var checkpoint = context.checkpoint(1234);
        NativeContext restored = NativeContext.restore(checkpoint.content(), binding, options);
        assertEquals(prompt, restored.prompt);
        assertEquals(1234, restored.elapsedNanos);
        assertEquals(context.modelTurns, restored.modelTurns);
        assertEquals(context.totalTokens, restored.totalTokens);
        assertEquals(context.outputRemaining, restored.outputRemaining);

        String oversized = prompt + "x";
        assertThrows(NativeModelException.class, () -> NativeContext.fresh(oversized, binding, options));
        ObjectNode image = (ObjectNode) new ObjectMapper().readTree(checkpoint.content());
        image.put("prompt", oversized);
        assertThrows(NativeModelException.class, () -> NativeContext.restore(image.toString(), binding, options));
    }
}
