package io.execvori.runtime.nativeapi;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Pure local checkpoint validation: no filesystem profile, child process or model client is opened. */
class NativeMcpCheckpointTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String BINDING = "a".repeat(64);

    @Test void postModelImagesCannotEraseTheFrozenMcpCatalogWhileInitialImagesRemainValid() throws Exception {
        NativeOptions options = options();
        NativeContext initial = NativeContext.fresh("Synthetic MCP checkpoint", BINDING, options);
        assertEquals("", NativeContext.restore(initial.checkpoint(0).content(), BINDING, options).mcpCatalogSha256);
        for (boolean pending : List.of(false, true)) {
            NativeContext context = NativeContext.fresh("Synthetic MCP checkpoint", BINDING, options);
            context.mcpCatalogSha256 = "b".repeat(64); context.modelTurns = 1; context.totalTokens = 3;
            List<NativeModel.ToolCall> calls = pending
                    ? List.of(new NativeModel.ToolCall("mcp-call-1", McpClient.modelName("fixture", "echo"), "{}")) : List.of();
            if (pending) context.seenCallIds.add("mcp-call-1");
            context.appendModelTurn(new NativeModel.Turn("Observed a complete accounted turn", calls, new NativeModel.Usage(2, 1, 3)));
            ObjectNode image = (ObjectNode) JSON.readTree(context.checkpoint(0).content());
            assertEquals("b".repeat(64), NativeContext.restore(image.toString(), BINDING, options).mcpCatalogSha256);
            image.put("mcpCatalogSha256", "");
            assertThrows(NativeModelException.class, () -> NativeContext.restore(image.toString(), BINDING, options));
            image.putNull("mcpCatalogSha256");
            assertThrows(NativeModelException.class, () -> NativeContext.restore(image.toString(), BINDING, options));
            image.remove("mcpCatalogSha256");
            assertThrows(NativeModelException.class, () -> NativeContext.restore(image.toString(), BINDING, options));
        }
    }

    @Test void previousCheckpointVersionIsExplicitlyRejectedWithoutACompatibilityFallback() throws Exception {
        NativeOptions options = options();
        ObjectNode image = (ObjectNode) JSON.readTree(NativeContext.fresh("Synthetic MCP checkpoint", BINDING, options).checkpoint(0).content());
        image.put("version", 1);
        assertThrows(NativeModelException.class, () -> NativeContext.restore(image.toString(), BINDING, options));
    }

    private NativeOptions options() {
        NativeOptions base = NativeOptions.disabled(); McpOptions defaults = McpOptions.defaults();
        String java = Path.of(System.getProperty("java.home"), "bin", System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toAbsolutePath().toString();
        McpOptions mcp = new McpOptions(Map.of("fixture", new McpOptions.Server(List.of(java, "-version"), Set.of("echo"), Set.of())),
                defaults.requestTimeout(), defaults.maxMessageBytes(), defaults.maxTools(), defaults.maxPages(), defaults.maxOutputChars());
        return new NativeOptions(base.enabled(), base.endpoint(), base.model(), base.apiKeyEnvironment(), base.allowLoopbackHttp(),
                base.requestTimeout(), base.runTimeout(), base.maxTurns(), base.maxToolCalls(), base.maxReportedTokens(),
                base.maxCompletionTokens(), base.maxRequestBytes(), base.maxResponseBytes(), base.maxOutputChars(), base.maxFileBytes(),
                base.commandTimeout(), base.commands(), base.maxContextBytes(), base.context(), mcp);
    }
}
