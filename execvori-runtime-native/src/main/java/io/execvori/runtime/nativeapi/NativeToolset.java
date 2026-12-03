package io.execvori.runtime.nativeapi;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.execvori.runtime.spi.ApprovalHandler;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.RuntimeApproval;
import io.execvori.runtime.spi.RuntimeCleanupException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;

/** One attempt's frozen tools. Repository guidance and MCP metadata confer no execution authority. */
final class NativeToolset implements AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(32)
                    .maxStringLength(1_048_576).maxNumberLength(64).build()).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final NativeOptions options;
    private final Path workspace;
    private final RepositoryContext repository;
    private final NativeTools local;
    private final Map<String, McpClient> clients = new TreeMap<>();
    private final Map<String, McpClient.Tool> mcpTools = new TreeMap<>();

    NativeToolset(Path workspace, NativeOptions options, RepositoryContext repository) {
        this.options = options; this.workspace = workspace; this.repository = repository;
        local = new NativeTools(workspace, options.commands(), options.commandTimeout(),
                options.maxFileBytes(), options.maxOutputChars());
    }

    void openServer(String id, String executableSha256, CancellationToken token, Consumer<EventPayload> events) {
        check(token); assertCurrent();
        if (clients.containsKey(id)) throw new NativeTools.ToolException("An MCP server may start only once per attempt");
        McpClient client = McpClient.open(id, options.mcp().servers().get(id), workspace, options.mcp(),
                executableSha256, token, events);
        clients.put(id, client);
        for (McpClient.Tool tool : client.tools()) {
            if (mcpTools.putIfAbsent(tool.modelName(), tool) != null)
                throw new NativeTools.ToolException("Discovered MCP tool names collide");
        }
        if (mcpTools.size() > options.mcp().maxTools())
            throw new NativeTools.ToolException("The combined MCP tool catalog exceeds its configured limit");
        assertCurrent();
    }

    String catalogSha256() {
        if (clients.isEmpty()) return "";
        var catalog = JSON.createObjectNode();
        clients.forEach((id, client) -> catalog.put(id, client.manifestSha256()));
        return sha256(catalog.toString());
    }

    String catalogEvidence() {
        ObjectNode manifest = JSON.createObjectNode().put("protocol", "2025-11-25")
                .put("sha256", catalogSha256()).put("trust", "All calls require approval; metadata and hints grant no authority.");
        var servers = manifest.putObject("servers");
        clients.forEach((id, client) -> servers.put(id, client.manifestSha256()));
        var tools = manifest.putArray("tools");
        mcpTools.values().forEach(tool -> tools.addObject().put("server", tool.serverId()).put("name", tool.name())
                .put("modelName", tool.modelName()).put("sha256", tool.sha256()));
        return manifest.toString();
    }

    List<NativeModel.ToolDefinition> definitions() {
        List<NativeModel.ToolDefinition> definitions = new ArrayList<>(local.definitions());
        definitions.add(NativeHarness.definition());
        if (!repository.skills().isEmpty()) {
            ObjectNode schema = JSON.createObjectNode().put("type", "object").put("additionalProperties", false);
            schema.putArray("required").add("name");
            var names = schema.putObject("properties").putObject("name").put("type", "string").putArray("enum");
            repository.skills().forEach(skill -> names.add(skill.name()));
            definitions.add(new NativeModel.ToolDefinition("load_skill",
                    "Load one explicitly selected, versioned and SHA-256-pinned local skill as subordinate guidance. "
                            + "This does not execute scripts, import references, grant permissions or enable tools.", schema));
        }
        mcpTools.values().forEach(tool -> definitions.add(tool.definition()));
        return List.copyOf(definitions);
    }

    void validate(NativeModel.ToolCall call) {
        if (call.name().equals("update_plan")) { NativeHarness.proposal(call); return; }
        if (call.name().equals("load_skill")) { skillName(call); return; }
        McpClient.Tool tool = mcpTools.get(call.name());
        if (tool != null) { clients.get(tool.serverId()).validate(tool, arguments(call)); return; }
        if (call.name().startsWith("mcp_")) throw new NativeTools.ToolException("The requested MCP tool is not in the frozen allowlisted catalog");
        if (options.context().repositoryInstructions() && List.of("read_file", "write_file", "list_files").contains(call.name())) {
            JsonNode path = arguments(call).path("path");
            if (path.isTextual()) RepositoryContext.validateScopePath(path.textValue());
        }
        local.validate(call);
    }

    /** Purely local preflight: no process, discovery, approval or provider request occurs here. */
    void validateSeed(NativeModel.ToolCall call) {
        if (!call.name().startsWith("mcp_")) { validate(call); return; }
        boolean configured = options.mcp().servers().entrySet().stream().anyMatch(server ->
                server.getValue().allowedTools().stream().anyMatch(name -> McpClient.modelName(server.getKey(), name).equals(call.name())));
        if (!configured) throw new NativeTools.ToolException("A checkpoint tool is no longer explicitly configured");
        arguments(call);
    }

    NativeTools.ToolResult execute(NativeModel.ToolCall call, ApprovalHandler approvals, CancellationToken token,
                                  Consumer<EventPayload> events) {
        check(token); assertCurrent(); validate(call);
        if (call.name().equals("load_skill")) {
            String skill = skillName(call);
            if (!approvals.authorizeRead(new RuntimeApproval(call.id(), "localRead",
                    "Load pinned local skill: " + skill + "\nWorkspace: " + workspace,
                    "load_skill", skill, true), token))
                return new NativeTools.ToolResult("The pinned skill read was denied by the configured permission policy", true, null, false);
            check(token); assertCurrent();
            return new NativeTools.ToolResult(repository.loadSkill(skill), false, null, false);
        }
        McpClient.Tool tool = mcpTools.get(call.name());
        if (tool == null) {
            NativeTools.ToolResult result = local.execute(call, approvals, token, events);
            assertCurrent(); return result;
        }
        JsonNode arguments = arguments(call);
        String description = "Call MCP tool: " + tool.serverId() + "/" + tool.name()
                + "\nWorkspace: " + workspace + "\nTool definition SHA-256: " + tool.sha256()
                + "\nExact arguments (JSON): " + arguments
                + "\n\nThis request is sent to the approved local MCP host program. It may read or change host files,"
                + " access the network or call other services using its own permissions. Tool read-only and idempotency hints"
                + " are untrusted. Approval applies only to these arguments and this frozen tool definition.";
        if (description.length() > 65_536)
            throw new NativeTools.ToolException("The complete MCP request cannot fit in an approval");
        boolean approved = approvals.approve(new RuntimeApproval(call.id(), "mcpToolCall", description), token);
        check(token); assertCurrent();
        if (!approved) return new NativeTools.ToolResult("The MCP tool call was denied; no request was sent.", true, null, false);
        NativeTools.ToolResult result = clients.get(tool.serverId()).call(tool, arguments, token);
        assertCurrent(); return result;
    }

    String skillName(NativeModel.ToolCall call) {
        JsonNode value = arguments(call);
        if (value.path("name").isTextual()) repository.loadSkill(value.path("name").textValue());
        if (value.size() != 1 || !value.path("name").isTextual())
            throw new NativeTools.ArgumentSchemaException("load_skill requires only a selected skill name");
        String name = value.path("name").textValue();
        repository.loadSkill(name);
        return name;
    }

    void assertCurrent() {
        repository.assertUnchanged();
        clients.values().forEach(McpClient::assertCatalogCurrent);
    }

    @Override public void close() {
        RuntimeException failure = null;
        for (McpClient client : clients.values()) {
            try { client.close(); } catch (RuntimeException uncertain) { failure = uncertain; }
        }
        try { local.close(); } catch (RuntimeException uncertain) { failure = uncertain; }
        if (failure != null) throw new RuntimeCleanupException("Native local tool/MCP process cleanup could not be confirmed");
    }

    private JsonNode arguments(NativeModel.ToolCall call) {
        try {
            if (call.arguments() == null || call.arguments().getBytes(StandardCharsets.UTF_8).length > options.maxResponseBytes())
                throw new NativeTools.ToolException("Tool arguments exceed their supported bound");
            JsonNode value = JSON.readTree(call.arguments());
            if (value == null || !value.isObject()) throw new NativeTools.ToolException("Tool arguments must be a JSON object");
            return value;
        } catch (java.io.IOException invalid) { throw new NativeTools.ToolException("Tool arguments are malformed"); }
    }

    private static void check(CancellationToken token) {
        if (token.isCancellationRequested() || Thread.currentThread().isInterrupted())
            throw new CancellationException("Native extension activity canceled");
    }

    private static String sha256(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
