package io.execvori.runtime.nativeapi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.execvori.runtime.spi.CancellationSource;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.EventPayload;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class McpClientTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path temporary;

    private Path workspace() throws Exception { return Files.createTempDirectory(temporary, "mcp-").toRealPath(); }
    private McpOptions.Server server(String scenario) throws Exception {
        Path java = Path.of(System.getProperty("java.home"), "bin", System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toRealPath();
        return new McpOptions.Server(List.of(java.toString(), "-cp", System.getProperty("java.class.path"),
                McpServerFixture.class.getName(), scenario), Set.of("write_note", "echo"), Set.of());
    }
    private McpOptions options(Duration timeout) { return new McpOptions(Map.of(), timeout, 262144, 64, 8, 65536); }
    private McpClient open(String scenario, Path workspace, List<EventPayload> events) throws Exception {
        var server = server(scenario);
        return McpClient.open("fixture", server, workspace, options(Duration.ofSeconds(5)),
                McpClient.executableSha256(server), CancellationToken.NONE, events::add);
    }
    private McpClient.Tool tool(McpClient client) { return client.tools().stream().filter(tool -> tool.name().equals("write_note")).findFirst().orElseThrow(); }
    private ObjectNode arguments(String message) { return JSON.createObjectNode().put("message", message); }

    @Test void actualHandshakePaginationNamespacedAllowlistAndStructuredResultHaveBoundedProvenance() throws Exception {
        Path workspace = workspace(); List<EventPayload> events = new ArrayList<>(); String manifest;
        try (McpClient client = open("normal", workspace, events)) {
            assertEquals(2, client.tools().size()); assertFalse(client.tools().stream().anyMatch(tool -> tool.name().equals("hidden_tool")));
            var tool = tool(client); assertEquals(McpClient.modelName("fixture", "write_note"), tool.modelName());
            assertTrue(tool.modelName().matches("[A-Za-z0-9_-]{1,64}"));
            assertTrue(tool.definition().description().contains("separate user approval"));
            var result = client.call(tool, arguments("executed once"), CancellationToken.NONE);
            assertFalse(result.error()); assertFalse(result.truncated()); assertTrue(result.content().contains("fixture:executed once"));
            JsonNode structured = JSON.readTree(result.content().substring(result.content().indexOf("Structured JSON: ") + 17));
            Set<String> names = new java.util.HashSet<>(); structured.path("environmentNames").forEach(name -> names.add(name.asText()));
            assertTrue(names.containsAll(Set.of("PATH", "LANG", "LC_ALL")));
            Set<String> expectedEnvironment = new java.util.HashSet<>(Set.of("PATH", "LANG", "LC_ALL", "SystemRoot"));
            // CoreFoundation initializes its own encoding metadata after exec, even with a cleared launch environment.
            // See apple-oss-distributions/CF: CFRuntime.c and _CFStringGetUserDefaultEncoding in CFStringEncodings.c.
            if (System.getProperty("os.name").startsWith("Mac")) expectedEnvironment.add("__CF_USER_TEXT_ENCODING");
            assertTrue(expectedEnvironment.containsAll(names), names.toString());
            manifest = client.manifest(); assertTrue(client.manifestSha256().matches("[a-f0-9]{64}"));
            assertFalse(manifest.contains("THIS_TEXT_MUST_NOT_BECOME_INSTRUCTIONS"));
            assertFalse(manifest.contains("fixture-only-stderr-secret"));
            assertFalse(events.toString().contains("fixture-only-stderr-secret"));
            assertEquals("executed once\n", Files.readString(workspace.resolve("mcp-result.txt")));
            ObjectNode copied = (ObjectNode) tool.inputSchema(); copied.put("type", "null");
            assertEquals("object", tool.inputSchema().path("type").asText());
        }
        assertStopped(workspace);
        try (McpClient client = open("normal", workspace(), new ArrayList<>())) { assertEquals(manifest, client.manifest()); }
    }

    @Test void malformedWireVersionAndDiscoveryNeverInvokeAToolAndOwnedProcessesStop() throws Exception {
        for (String scenario : List.of("wrong-version", "wrong-id", "duplicate-json", "bad-utf8", "flood", "exit",
                "duplicate-tool", "cursor-cycle", "unsupported-schema", "missing-tool", "task-required")) {
            Path workspace = workspace(); List<EventPayload> events = new ArrayList<>();
            var failure = assertThrows(NativeTools.ToolException.class, () -> open(scenario, workspace, events), scenario);
            assertFalse(failure.getMessage().contains("fixture-only-stderr-secret"));
            assertFalse(Files.exists(workspace.resolve("mcp.calls")), scenario); assertStopped(workspace);
        }
    }

    @Test void argumentsAndFrozenToolIdentityAreCheckedBeforeAnyWireInvocation() throws Exception {
        Path workspace = workspace();
        try (McpClient client = open("normal", workspace, new ArrayList<>())) {
            var tool = tool(client);
            for (JsonNode arguments : List.of(JSON.createObjectNode(), arguments("x").put("extra", true),
                    arguments("x").put("count", 1.5), arguments("x").put("count", 5), JSON.createArrayNode()))
                assertThrows(NativeTools.ToolException.class, () -> client.call(tool, arguments, CancellationToken.NONE));
            var changed = new McpClient.Tool(tool.serverId(), tool.name(), tool.modelName(), "different description",
                    tool.inputSchema(), tool.outputSchema(), tool.sha256());
            assertThrows(NativeTools.ToolException.class, () -> client.call(changed, arguments("x"), CancellationToken.NONE));
            assertFalse(Files.exists(workspace.resolve("mcp.calls")));
            assertFalse(client.call(tool, arguments("allowed").put("count", 2.0), CancellationToken.NONE).error());
            assertEquals(1, Files.readAllLines(workspace.resolve("mcp.calls")).size());
        }
    }

    @Test void schemaSubsetRejectsUnknownKeywordsAndChecksNestedBoundsAndUnicodeWithoutFetchingReferences() throws Exception {
        JsonNode schema = JSON.readTree("""
                {"type":"object","required":["items"],"additionalProperties":false,"properties":{
                  "items":{"type":"array","minItems":1,"maxItems":2,"items":{"type":"string","minLength":1,"maxLength":2}},
                  "choice":{"enum":[1,2]},"value":{"type":"number","exclusiveMinimum":0,"maximum":2}}}
                """);
        McpSchema.validateSchema(schema);
        McpSchema.validateArguments(schema, JSON.readTree("{\"items\":[\"😀\"],\"choice\":1.0,\"value\":2}"));
        for (String bad : List.of("{\"items\":[]}", "{\"items\":[\"long\"]}", "{\"items\":[\"x\"],\"choice\":3}",
                "{\"items\":[\"x\"],\"value\":0}"))
            assertThrows(NativeTools.ToolException.class, () -> McpSchema.validateArguments(schema, JSON.readTree(bad)));
        assertThrows(NativeTools.ToolException.class, () -> McpSchema.validateArguments(schema,
                JSON.createObjectNode().set("items", JSON.createArrayNode().add("\uD800"))));
        for (String bad : List.of("{\"type\":\"object\",\"$ref\":\"https://untrusted.invalid\"}",
                "{\"type\":\"object\",\"properties\":{\"x\":{\"type\":\"string\",\"pattern\":\".*\"}}}",
                "{\"type\":\"object\",\"properties\":{\"x\":{\"enum\":[1,1.0]}}}"))
            assertThrows(NativeTools.ToolException.class, () -> McpSchema.validateSchema(JSON.readTree(bad)));
    }

    @Test void serverSamplingRootsAndElicitationAreDeniedWhilePingIsAnswered() throws Exception {
        Path workspace = workspace();
        try (McpClient client = open("server-requests", workspace, new ArrayList<>())) {
            assertFalse(client.call(tool(client), arguments("reviewed"), CancellationToken.NONE).error());
            assertTrue(Files.readString(workspace.resolve("mcp-client-denials.txt")).contains("sampling, roots and elicitation denied"));
        }
    }

    @Test void catalogMutationDuringCallLeavesActualEffectUnacceptedAndNeverRetries() throws Exception {
        Path workspace = workspace();
        try (McpClient client = open("change-on-call", workspace, new ArrayList<>())) {
            assertThrows(NativeTools.ToolException.class, () -> client.call(tool(client), arguments("one effect"), CancellationToken.NONE));
            assertThrows(NativeTools.ToolException.class, client::assertCatalogCurrent);
            assertThrows(NativeTools.ToolException.class, () -> client.call(tool(client), arguments("must not repeat"), CancellationToken.NONE));
            assertEquals("one effect\n", Files.readString(workspace.resolve("mcp-result.txt")));
            assertEquals(1, Files.readAllLines(workspace.resolve("mcp.calls")).size());
        }
    }

    @Test void catalogChangeWhileIdleIsObservedBeforeAnyNewOperation() throws Exception {
        Path workspace = workspace();
        try (McpClient client = open("change-idle", workspace, new ArrayList<>())) {
            Files.writeString(workspace.resolve("change.signal"), "change");
            await(() -> { try { client.assertCatalogCurrent(); return false; } catch (NativeTools.ToolException expected) { return true; } });
            assertThrows(NativeTools.ToolException.class, () -> client.call(tool(client), arguments("absent"), CancellationToken.NONE));
            assertFalse(Files.exists(workspace.resolve("mcp.calls")));
        }
    }

    @Test void unsupportedOrSchemaInvalidResultsAreUncertainButNormalToolErrorsAreReturned() throws Exception {
        for (String scenario : List.of("non-text-result", "bad-output")) {
            Path workspace = workspace();
            try (McpClient client = open(scenario, workspace, new ArrayList<>())) {
                assertThrows(NativeTools.ToolException.class, () -> client.call(tool(client), arguments("one effect"), CancellationToken.NONE));
                assertEquals(1, Files.readAllLines(workspace.resolve("mcp.calls")).size());
            }
        }
        try (McpClient client = open("tool-error", workspace(), new ArrayList<>())) {
            assertTrue(client.call(tool(client), arguments("tool refusal"), CancellationToken.NONE).error());
        }
    }

    @Test void timeoutAndBlockedInputStopActualOwnedProcessesAndJoinWritersWithoutRetry() throws Exception {
        for (String scenario : List.of("wait-call", "blocked-input")) {
            Path workspace = workspace(); var server = server(scenario);
            try (McpClient client = McpClient.open("fixture", server, workspace, options(Duration.ofSeconds(2)),
                    McpClient.executableSha256(server), CancellationToken.NONE, event -> { })) {
                String message = scenario.equals("blocked-input") ? "x".repeat(100000) : "unknown outcome";
                assertThrows(NativeTools.ToolException.class, () -> client.call(tool(client), arguments(message), CancellationToken.NONE));
                if (Files.exists(workspace.resolve("mcp.calls"))) assertEquals(1, Files.readAllLines(workspace.resolve("mcp.calls")).size());
            }
            assertStopped(workspace);
        }
    }

    @Test void cancellationDuringAnActualStartedCallStopsThePeerWithoutRepeatingItsEffect() throws Exception {
        Path workspace = workspace(); var token = new CancellationSource();
        try (McpClient client = open("wait-call", workspace, new ArrayList<>())) {
            CompletableFuture<Void> completion = CompletableFuture.runAsync(() ->
                    assertThrows(CancellationException.class, () -> client.call(tool(client), arguments("started once"), token)));
            await(() -> Files.exists(workspace.resolve("mcp.waiting"))); token.cancel(); completion.get(5, TimeUnit.SECONDS);
            assertEquals("started once\n", Files.readString(workspace.resolve("mcp-result.txt")));
        }
        assertStopped(workspace);
        Path idleWorkspace = workspace(); var lifetime = new CancellationSource(); var server = server("normal");
        try (McpClient client = McpClient.open("fixture", server, idleWorkspace, McpOptions.defaults(),
                McpClient.executableSha256(server), lifetime, event -> { })) {
            lifetime.cancel();
            assertThrows(CancellationException.class, client::assertCatalogCurrent);
            assertFalse(Files.exists(idleWorkspace.resolve("mcp.calls")));
        }
        assertStopped(idleWorkspace);
    }

    @Test void reviewedLaunchDigestAndExplicitEnvironmentAreValidatedBeforeStartingAProcess() throws Exception {
        Path workspace = workspace(); var server = server("normal");
        assertThrows(NativeTools.ToolException.class, () -> McpClient.open("fixture", server, workspace, McpOptions.defaults(),
                "0".repeat(64), CancellationToken.NONE, event -> fail("No process should start")));
        var missing = new McpOptions.Server(server.argv(), server.allowedTools(), Set.of("EX_MCP_TEST_MISSING_ENV_6A8BC932"));
        assertThrows(NativeTools.ToolException.class, () -> McpClient.open("fixture", missing, workspace, McpOptions.defaults(),
                McpClient.executableSha256(missing), CancellationToken.NONE, event -> fail("No process should start")));
        assertFalse(Files.exists(workspace.resolve("mcp.pid")));
        assertTrue(McpOptions.defaults().servers().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> new McpOptions.Server(List.of("relative-program"), Set.of("tool"), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new McpOptions.Server(List.of(server.argv().getFirst(), "\uD800"), Set.of("tool"), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new McpOptions.Server(server.argv(), Set.of(), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new McpOptions.Server(server.argv(), Set.of("tool"), Set.of("NAME=value")));
        assertNotEquals(McpClient.modelName("one", "a.b"), McpClient.modelName("one", "a_b"));
    }

    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) { if (condition.getAsBoolean()) return; Thread.sleep(10); }
        fail("Fixture condition did not become observable");
    }
    private static void assertStopped(Path workspace) throws Exception {
        if (!Files.exists(workspace.resolve("mcp.pid"))) return;
        long pid = Long.parseLong(Files.readString(workspace.resolve("mcp.pid")));
        assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false), "Owned MCP fixture remained alive");
    }
}
