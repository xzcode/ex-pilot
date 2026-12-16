package io.execvori.runtime.external;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

final class OpenCodeSession extends ExternalSession {
    private Path stateDirectory;
    private String providerSession;
    private long requestSequence;
    private final Set<String> incomingRequests = new HashSet<>();
    private final Map<String, String> tools = new HashMap<>();
    private final Set<String> completed = new HashSet<>();
    OpenCodeSession(ExternalRuntime owner, Path workspace, Session metadata) {
        // The required Node guard verifies native fstat.nlink even where the JDK has no unix:nlink.
        super(owner, workspace, metadata, new WorkspaceBoundary(workspace, false));
    }

    @Override RunState perform(Execution execution) throws IOException, InterruptedException {
        incomingRequests.clear(); tools.clear(); completed.clear(); providerSession = null; requestSequence = 0;
        ((OpenCodeRuntime) owner).requireIsolatedDatabase();
        try { ((OpenCodeRuntime) owner).verifyWorkspace(workspace); }
        catch (IOException unsupported) { throw new ProviderException(unsupported.getMessage()); }
        stateDirectory = Files.createTempDirectory("execvori-opencode-");
        try { Files.setPosixFilePermissions(stateDirectory, PosixFilePermissions.fromString("rwx------")); }
        catch (UnsupportedOperationException ignored) { }
        Path plugin = Files.createDirectory(stateDirectory.resolve("plugin"));
        Path guard = plugin.resolve("guard.mjs"), proof = stateDirectory.resolve("ready.json"), ticket = stateDirectory.resolve("authorized.json");
        Files.writeString(plugin.resolve("package.json"), "{\"name\":\"execvori-workspace-guard\",\"type\":\"module\",\"exports\":\"./guard.mjs\"}");
        try (var resource = getClass().getResourceAsStream("opencode-guard.mjs")) {
            if (resource == null) throw new IOException("Missing guard resource");
            Files.copy(resource, guard);
        }
        String nonce = UUID.randomUUID().toString();
        ObjectNode config = object();
        String inherited = System.getenv("OPENCODE_CONFIG_CONTENT");
        if (inherited != null && !inherited.isBlank()) {
            JsonNode original = JsonProcess.JSON.readTree(inherited);
            if (!original.isObject()) throw new ProviderException("OpenCode inline configuration is not a JSON object");
            config = ((ObjectNode) original).deepCopy();
        }
        config.put("formatter", false).put("warming", false).put("snapshots", false).put("automations", false).put("share", "disabled");
        if (options.model() != null) config.put("model", options.model());
        // Preserve the operator's agent and all configured permission rules. The guard can only narrow them.
        config.withArray("permissions").addObject().put("action", "execute").put("resource", "*").put("effect", "deny");
        config.withArray("permissions").addObject().put("action", "external_directory").put("resource", "*").put("effect", "deny");
        // Existing policy rules are retained after the restrictive overlay. Managed/organization policy has higher authority.
        JsonNode inheritedPolicies = config.path("policies").deepCopy();
        ArrayNode policies = config.putArray("policies");
        for (String action : List.of("mcp.use", "skill.use", "plugin.use", "websearch.use"))
            policies.addObject().put("action", action).put("resource", "*").put("effect", "deny");
        policies.addObject().put("action", "plugin.use").put("resource", plugin.toString()).put("effect", "allow");
        if (inheritedPolicies.isArray()) inheritedPolicies.forEach(policies::add);
        ArrayNode plugins = config.withArray("plugins");
        plugins.addObject().put("package", plugin.toString()).putObject("options")
                .put("root", workspace.toString()).put("proof", proof.toString()).put("ticket", ticket.toString()).put("nonce", nonce);
        execution.launch(owner.command("acp"), Map.of("OPENCODE_CONFIG_CONTENT", config.toString(),
                "OPENCODE_DB", ":memory:",
                "OPENCODE_DISABLE_CLAUDE_CODE", "true",
                "OPENCODE_FILEWATCHER_DISABLE", "true"));
        JsonNode initialize = call(execution, "initialize", object().put("protocolVersion", 1)
                .set("clientCapabilities", object().put("terminal", false).set("fs", object().put("readTextFile", false).put("writeTextFile", false))));
        if (initialize.path("protocolVersion").asInt(-1) != 1
                || !initialize.path("agentInfo").path("name").asText().equalsIgnoreCase("opencode")
                || !initialize.path("agentInfo").path("version").asText().equals("2.4.3"))
            throw new ProviderException("OpenCode returned an unsupported ACP identity or version");
        // ACP v1 requires explicit negotiation of non-baseline prompt content.
        JsonNode imageCapability = initialize.path("agentCapabilities").path("promptCapabilities").path("image");
        if (!execution.images.isEmpty() && (!imageCapability.isBoolean() || !imageCapability.booleanValue()))
            throw new ProviderException("OpenCode did not advertise ACP image input; no task was submitted");
        ObjectNode newSession = object().put("cwd", workspace.toString()); newSession.putArray("mcpServers");
        JsonNode session = call(execution, "session/new", newSession);
        providerSession = identifier(session.path("sessionId"));
        if (!Files.isRegularFile(proof) || Files.size(proof) > 8192)
            throw new ProviderException("OpenCode did not activate the required workspace guard; no task was submitted");
        JsonNode activeGuard = JsonProcess.JSON.readTree(Files.readString(proof));
        if (!nonce.equals(activeGuard.path("nonce").asText()) || activeGuard.path("guardVersion").asInt() != 2
                || !workspace.equals(Path.of(activeGuard.path("root").asText()).toRealPath()))
            throw new ProviderException("OpenCode workspace guard acknowledgement is invalid");
        if (options.model() != null) select(execution, "model", options.model());
        Files.writeString(ticket, object().put("nonce", nonce).put("sessionId", providerSession).toString());
        try { Files.setPosixFilePermissions(ticket, PosixFilePermissions.fromString("rw-------")); }
        catch (UnsupportedOperationException ignored) { }
        execution.start(providerSession);
        ObjectNode prompt = object().put("sessionId", providerSession);
        ArrayNode blocks = prompt.putArray("prompt");
        blocks.addObject().put("type", "text").put("text", execution.request.prompt());
        for (var image : execution.images)
            blocks.addObject().put("type", "image").put("mimeType", image.mediaType())
                    .put("data", java.util.Base64.getEncoder().encodeToString(image.bytes()));
        JsonNode result = call(execution, "session/prompt", prompt);
        String reason = result.path("stopReason").asText();
        if (reason.equals("cancelled")) return RunState.CANCELED;
        if (!reason.equals("end_turn") || !completed.containsAll(tools.keySet())) return RunState.FAILED;
        return RunState.SUCCEEDED;
    }

    private void select(Execution execution, String id, String value) throws IOException, InterruptedException {
        JsonNode selected = call(execution, "session/set_config_option", object().put("sessionId", providerSession).put("configId", id).put("value", value));
        boolean confirmed = false;
        for (JsonNode option : selected.path("configOptions")) if (id.equals(option.path("id").asText()) && value.equals(option.path("currentValue").asText())) confirmed = true;
        if (!confirmed) throw new ProviderException("OpenCode did not confirm the requested session configuration");
    }

    private JsonNode call(Execution execution, String method, ObjectNode params) throws IOException, InterruptedException {
        String requestId = "execvori-" + ++requestSequence;
        execution.send(object().put("jsonrpc", "2.0").put("id", requestId).put("method", method).set("params", params));
        while (true) {
            JsonNode message = execution.receive(); if (message == null) continue;
            if (!"2.0".equals(message.path("jsonrpc").asText())) throw new ProviderException("OpenCode returned a malformed ACP frame");
            if (!message.has("method")) {
                if (!message.path("id").isTextual() || !requestId.equals(message.path("id").textValue()))
                    throw new ProviderException("OpenCode response does not match its request");
                if (message.has("error")) throw new ProviderException("OpenCode rejected the request or reported a provider error");
                if (!message.path("result").isObject()) throw new ProviderException("OpenCode returned an invalid response result");
                return message.path("result");
            }
            if (message.has("id")) permission(execution, message);
            else update(execution, message);
        }
    }

    private void update(Execution execution, JsonNode message) {
        if (!"session/update".equals(message.path("method").asText())) throw new ProviderException("OpenCode sent an unsupported notification");
        JsonNode params = message.path("params"), update = params.path("update");
        if (providerSession != null && !providerSession.equals(params.path("sessionId").asText()))
            throw new ProviderException("OpenCode update belongs to a different session");
        String type = update.path("sessionUpdate").asText();
        switch (type) {
            case "agent_message_chunk" -> {
                if (!"text".equals(update.path("content").path("type").asText())) throw new ProviderException("Unsupported OpenCode response content");
                execution.text(update.path("content").path("text").asText());
            }
            case "tool_call" -> {
                String id = identifier(update.path("toolCallId"));
                String name = update.path("name").asText(update.path("kind").asText("file"));
                if (tools.putIfAbsent(id, name) != null) throw new ProviderException("OpenCode repeated a tool identity");
                if (Set.of("completed", "failed").contains(update.path("status").asText())) completed.add(id);
                execution.tool(id, name, update.path("status").asText("pending"), update.path("title").asText("Scoped file tool"), "");
            }
            case "tool_call_update" -> {
                String id = identifier(update.path("toolCallId"));
                if (!tools.containsKey(id)) throw new ProviderException("OpenCode updated an unknown tool");
                String status = update.path("status").asText("in_progress");
                if (Set.of("completed", "failed").contains(status)) completed.add(id);
                execution.tool(id, tools.get(id), status, update.path("title").asText("Scoped file tool"), content(update.path("content")));
                if (status.equals("completed")) for (JsonNode piece : update.path("content")) if ("diff".equals(piece.path("type").asText()))
                    execution.artifact("opencode-file-change.json", piece.toString(), "opencode:session=" + providerSession + ";tool=" + id);
            }
            case "available_commands_update", "config_option_update", "current_mode_update", "session_info_update", "agent_thought_chunk", "plan", "usage_update" -> { }
            default -> throw new ProviderException("OpenCode returned an unsupported session update");
        }
    }

    private void permission(Execution execution, JsonNode message) throws IOException {
        JsonNode rpcId = message.path("id");
        if (!rpcId.isTextual() && !rpcId.isIntegralNumber()) throw new ProviderException("Invalid OpenCode permission identity");
        String key = rpcId.toString();
        if (!incomingRequests.add(key)) throw new ProviderException("OpenCode repeated a permission request");
        if (!"session/request_permission".equals(message.path("method").asText()))
            throw new ProviderException("OpenCode requested an unsupported client capability");
        boolean allowed = false;
        JsonNode params = message.path("params");
        if ("session/request_permission".equals(message.path("method").asText()) && providerSession != null
                && providerSession.equals(params.path("sessionId").asText())) allowed = approve(execution, key, params.path("toolCall"));
        String option = null;
        for (JsonNode candidate : params.path("options")) if ((allowed ? "allow_once" : "reject_once").equals(candidate.path("kind").asText())) {
            option = identifier(candidate.path("optionId")); break;
        }
        ObjectNode result = object(), outcome = result.putObject("outcome");
        if (option == null) outcome.put("outcome", "cancelled");
        else outcome.put("outcome", "selected").put("optionId", option);
        ObjectNode response = object().put("jsonrpc", "2.0"); response.set("id", rpcId); response.set("result", result);
        execution.send(response);
    }

    private boolean approve(Execution execution, String id, JsonNode call) throws IOException {
        if (!"edit".equals(call.path("kind").asText()) || !call.path("content").isArray() || call.path("content").isEmpty()) return false;
        Map<Path, String> before = new HashMap<>();
        StringBuilder description = new StringBuilder("OpenCode proposed file changes:\n");
        for (JsonNode diff : call.path("content")) {
            if (!"diff".equals(diff.path("type").asText()) || !diff.path("newText").isTextual()
                    || !(diff.path("oldText").isTextual() || diff.path("oldText").isNull())) return false;
            Path path;
            try { path = boundary.path(diff.path("path").asText(), true); }
            catch (IOException | RuntimeException invalid) { return false; }
            boolean exists = Files.exists(path);
            if (exists && (!Files.isRegularFile(path) || Files.size(path) > 65536)) return false;
            String old = exists ? Files.readString(path) : null;
            if (!java.util.Objects.equals(old, diff.path("oldText").isNull() ? null : diff.path("oldText").textValue())) return false;
            if (before.containsKey(path)) return false;
            before.put(path, old);
            description.append(workspace.relativize(path).toString().replace('\\', '/')).append("\nBefore:\n").append(old == null ? "(new file)" : old)
                    .append("\nAfter:\n").append(diff.path("newText").textValue()).append('\n');
            if (description.length() > Math.min(131072, options.maxOutputChars())) return false;
        }
        if (!execution.approve(id, "fileChange", description.toString())) return false;
        for (var entry : before.entrySet()) {
            if (!boundary.path(entry.getKey().toString(), true).equals(entry.getKey())) return false;
            String current = Files.exists(entry.getKey()) ? Files.readString(entry.getKey()) : null;
            if (!java.util.Objects.equals(current, entry.getValue())) return false;
        }
        return true;
    }
    private String content(JsonNode content) {
        StringBuilder result = new StringBuilder();
        if (content.isArray()) for (JsonNode piece : content) {
            if ("content".equals(piece.path("type").asText()) && "text".equals(piece.path("content").path("type").asText())) {
                result.append(clip(piece.path("content").path("text").asText(), Math.max(0, options.maxOutputChars() - result.length())));
            }
        }
        return result.toString();
    }
    @Override void afterStop() {
        if (stateDirectory == null) return;
        for (String file : List.of("ready.json", "authorized.json", "plugin/guard.mjs", "plugin/package.json", "plugin")) try { Files.deleteIfExists(stateDirectory.resolve(file)); } catch (IOException ignored) { }
        try { Files.deleteIfExists(stateDirectory); } catch (IOException ignored) { }
        stateDirectory = null;
    }
}
