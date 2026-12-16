package io.execvori.runtime.external;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

final class ClaudeCodeSession extends ExternalSession {
    private static final Set<String> TOOLS = Set.of("Read", "Grep", "Edit", "Write");
    private static final String HOOK = "execvori_workspace_guard";
    ClaudeCodeSession(ExternalRuntime owner, Path workspace, Session metadata) { super(owner, workspace, metadata); }

    @Override RunState perform(Execution execution) throws IOException, InterruptedException {
        ((ClaudeCodeRuntime) owner).requireSupportedFilesystem();
        try { ((ClaudeCodeRuntime) owner).verifyWorkspace(workspace); }
        catch (IOException unsupported) { throw new ProviderException(unsupported.getMessage()); }
        String providerSession = UUID.randomUUID().toString();
        ObjectNode settings = object().put("disableClaudeAiConnectors", true).put("autoMemoryEnabled", false);
        settings.putObject("permissions").putArray("ask").add("Read").add("Grep").add("Edit").add("Write");
        List<String> command = owner.command("--print", "--verbose", "--input-format", "stream-json", "--output-format", "stream-json",
                "--include-partial-messages", "--permission-prompt-tool", "stdio", "--permission-mode", "default",
                "--tools", "Read,Grep,Edit,Write", "--setting-sources=", "--settings", settings.toString(),
                "--strict-mcp-config", "--mcp-config", "{\"mcpServers\":{}}", "--disable-slash-commands",
                "--no-session-persistence", "--session-id", providerSession);
        if (options.model() != null) { command.add("--model"); command.add(options.model()); }
        execution.launch(command, Map.of("CLAUDE_CODE_DISABLE_AUTO_MEMORY", "1"));
        String initializeId = UUID.randomUUID().toString();
        ObjectNode initialize = object().put("type", "control_request").put("request_id", initializeId);
        ObjectNode payload = initialize.putObject("request").put("subtype", "initialize");
        payload.putArray("skills");
        payload.putObject("hooks").putArray("PreToolUse").addObject().put("matcher", ".*").put("timeout", 30)
                .put("onFailure", "block").putArray("hookCallbackIds").add(HOOK);
        execution.send(initialize);
        JsonNode initialized = null;
        while (initialized == null) {
            JsonNode message = execution.receive();
            if (message == null) continue;
            if (!message.path("type").asText().equals("control_response")
                    || !message.path("response").path("request_id").asText().equals(initializeId))
                throw new ProviderException("Claude emitted unexpected traffic before initialization");
            if (!message.path("response").path("subtype").asText().equals("success"))
                throw new ProviderException("Claude rejected control initialization");
            initialized = message.path("response").path("response");
        }
        if (!initialized.path("hook_on_failure_supported").asBoolean(false)
                || initialized.path("hooks_applied").isBoolean() && !initialized.path("hooks_applied").asBoolean())
            throw new ProviderException("Installed Claude does not confirm fail-closed workspace hooks; no task was submitted");
        execution.start(providerSession);
        ObjectNode user = object().put("type", "user").put("session_id", providerSession).put("client_composed", true);
        ObjectNode userMessage = user.putObject("message").put("role", "user");
        // Preserve the established text-only shape. Images travel as original bytes in
        // SDK streaming input, not as workspace paths or remote URLs.
        if (execution.images.isEmpty()) userMessage.put("content", execution.request.prompt());
        else {
            var blocks = userMessage.putArray("content");
            blocks.addObject().put("type", "text").put("text", execution.request.prompt());
            for (var image : execution.images) {
                blocks.addObject().put("type", "image").putObject("source")
                        .put("type", "base64").put("media_type", image.mediaType())
                        .put("data", java.util.Base64.getEncoder().encodeToString(image.bytes()));
            }
        }
        user.putNull("parent_tool_use_id");
        execution.send(user);
        Set<String> requestIds = new HashSet<>();
        Map<String, String> tools = new HashMap<>();
        Set<String> finishedTools = new HashSet<>();
        boolean systemInitialized = false;
        boolean streamed = false;
        while (true) {
            JsonNode message = execution.receive();
            if (message == null) continue;
            String type = message.path("type").asText();
            if (message.hasNonNull("session_id") && !providerSession.equals(message.path("session_id").asText()))
                throw new ProviderException("Claude message belongs to an unexpected session");
            switch (type) {
                case "control_request" -> control(execution, message, requestIds);
                case "system" -> {
                    if (message.path("subtype").asText().equals("init")) {
                        if (systemInitialized) throw new ProviderException("Claude initialized a session twice");
                        if (!workspace.equals(Path.of(message.path("cwd").asText()).toRealPath())
                                || !"default".equals(message.path("permissionMode").asText())
                                || !message.path("tools").isArray()) throw new ProviderException("Claude effective workspace or permissions differ from the requested boundary");
                        for (JsonNode tool : message.path("tools")) if (!TOOLS.contains(tool.asText()))
                            throw new ProviderException("Claude exposed an unsupported tool");
                        for (JsonNode server : message.path("mcp_servers")) if (!"disabled".equals(server.path("status").asText()))
                            throw new ProviderException("Claude exposed an active MCP server");
                        systemInitialized = true;
                    }
                    // Non-executing system notifications such as status/hook progress carry no task output.
                }
                case "stream_event" -> {
                    if (!systemInitialized) throw new ProviderException("Claude streamed before system initialization");
                    JsonNode event = message.path("event");
                    if (event.path("type").asText().equals("content_block_delta")
                            && event.path("delta").path("type").asText().equals("text_delta")) {
                        execution.text(event.path("delta").path("text").asText()); streamed = true;
                    }
                }
                case "assistant" -> {
                    if (!systemInitialized) throw new ProviderException("Claude output preceded system initialization");
                    for (JsonNode content : message.path("message").path("content")) {
                        if ("text".equals(content.path("type").asText()) && !streamed) execution.text(content.path("text").asText());
                        if ("tool_use".equals(content.path("type").asText())) {
                            String toolId = identifier(content.path("id")), name = identifier(content.path("name"));
                            if (!TOOLS.contains(name) || tools.putIfAbsent(toolId, name) != null)
                                throw new ProviderException("Claude emitted an unsupported or duplicate tool call");
                            execution.tool(toolId, name, "running", "Scoped file tool", "");
                        }
                    }
                    streamed = false;
                }
                case "user" -> {
                    for (JsonNode content : message.path("message").path("content")) {
                        if (!"tool_result".equals(content.path("type").asText())) continue;
                        String toolId = identifier(content.path("tool_use_id"));
                        if (!tools.containsKey(toolId) || !finishedTools.add(toolId)) throw new ProviderException("Claude tool result has no matching active call");
                        execution.tool(toolId, tools.get(toolId), content.path("is_error").asBoolean(false) ? "failed" : "completed",
                                "Scoped file tool", textContent(content.path("content")));
                    }
                }
                case "result" -> {
                    if (!systemInitialized || !providerSession.equals(message.path("session_id").asText()))
                        throw new ProviderException("Claude result has no matched initialized session");
                    boolean success = "success".equals(message.path("subtype").asText()) && message.path("is_error").isBoolean()
                            && !message.path("is_error").asBoolean() && finishedTools.containsAll(tools.keySet());
                    return success ? RunState.SUCCEEDED : RunState.FAILED;
                }
                case "control_cancel_request", "keep_alive", "tool_progress", "tool_use_summary", "rate_limit_event" -> { }
                default -> throw new ProviderException("Claude emitted an unsupported protocol message");
            }
        }
    }

    private void control(Execution execution, JsonNode message, Set<String> seen) throws IOException {
        String requestId = identifier(message.path("request_id"));
        if (!seen.add(requestId)) throw new ProviderException("Claude reused a control request identity");
        JsonNode request = message.path("request");
        ObjectNode response = object();
        if ("hook_callback".equals(request.path("subtype").asText())) {
            if (!HOOK.equals(request.path("callback_id").asText())) throw new ProviderException("Claude invoked an unregistered hook");
            JsonNode input = request.path("input");
            boolean allowed = "PreToolUse".equals(input.path("hook_event_name").asText())
                    && allowedTool(input.path("tool_name").asText(), input.path("tool_input"));
            response.putObject("hookSpecificOutput").put("hookEventName", "PreToolUse")
                    .put("permissionDecision", allowed ? "ask" : "deny")
                    .put("permissionDecisionReason", allowed ? "Execvori validates each scoped file operation" : "Operation is outside the supported workspace boundary");
        } else if ("can_use_tool".equals(request.path("subtype").asText())) {
            String tool = request.path("tool_name").asText();
            JsonNode input = request.path("input");
            boolean allowed = allowedTool(tool, input);
            if (allowed && Set.of("Edit", "Write").contains(tool)) allowed = approveChange(execution, requestId, tool, input);
            response.put("behavior", allowed ? "allow" : "deny");
            if (allowed) response.set("updatedInput", input);
            else response.put("message", "Execvori declined the unsupported, changed, or unapproved file operation");
        } else throw new ProviderException("Claude requested an unsupported control capability");
        ObjectNode envelope = object().put("type", "control_response");
        envelope.putObject("response").put("subtype", "success").put("request_id", requestId).set("response", response);
        execution.send(envelope);
    }

    private boolean allowedTool(String tool, JsonNode input) {
        if (!boundary.claudeTool(tool, input)) return false;
        try {
            Path file = boundary.path(input.path(tool.equals("Grep") ? "path" : "file_path").asText(), Set.of("Edit", "Write").contains(tool));
            ClaudePreflight.verifyFileSources(workspace, file);
            return true;
        } catch (IOException | RuntimeException unsupported) { return false; }
    }

    private boolean approveChange(Execution execution, String requestId, String tool, JsonNode input) throws IOException {
        Path target;
        try { target = boundary.path(input.path("file_path").asText(), true); }
        catch (IOException invalid) { return false; }
        boolean exists = Files.exists(target);
        if (exists && (!Files.isRegularFile(target) || Files.size(target) > 65536)) return false;
        String before = exists ? Files.readString(target) : "";
        String after;
        if (tool.equals("Write")) {
            if (!input.path("content").isTextual()) return false;
            after = input.path("content").textValue();
        } else {
            if (!exists || !input.path("old_string").isTextual() || !input.path("new_string").isTextual()) return false;
            String old = input.path("old_string").textValue(), replacement = input.path("new_string").textValue();
            int position = before.indexOf(old);
            if (old.isEmpty() || position < 0) return false;
            boolean all = input.path("replace_all").asBoolean(false);
            if (!all && before.indexOf(old, position + old.length()) >= 0) return false;
            after = all ? before.replace(old, replacement) : before.substring(0, position) + replacement + before.substring(position + old.length());
        }
        if (after.length() > 65536) return false;
        String description = tool + " " + workspace.relativize(target).toString().replace('\\', '/') + "\n\nBefore:\n" + before + "\n\nAfter:\n" + after;
        if (!execution.approve(requestId, "fileChange", description)) return false;
        if (!boundary.path(input.path("file_path").asText(), true).equals(target) || exists != Files.exists(target)
                || exists && !before.equals(Files.readString(target))) return false;
        return true;
    }
    private String textContent(JsonNode node) {
        if (node.isTextual()) return node.textValue();
        StringBuilder text = new StringBuilder();
        if (node.isArray()) for (JsonNode content : node) if ("text".equals(content.path("type").asText())) {
            if (text.length() >= options.maxOutputChars()) break;
            text.append(clip(content.path("text").asText(), options.maxOutputChars() - text.length()));
        }
        return text.toString();
    }
}
