package io.execvori.runtime.external;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Test-only NDJSON processes. They do not contact a model or authenticate. */
public final class ProviderFixture {
    static final BufferedReader INPUT = new BufferedReader(new InputStreamReader(System.in));
    static ObjectNode object() { return JsonProcess.JSON.createObjectNode(); }
    static void send(JsonNode node) { System.out.println(node); System.out.flush(); }
    static JsonNode read() throws Exception { String text = INPUT.readLine(); return text == null ? null : JsonProcess.JSON.readTree(text); }
    public static void main(String[] args) throws Exception {
        String provider = args[0], scenario = args[1];
        if (Arrays.asList(args).contains("--version")) { System.out.println(provider.equals("claude") ? "2.1.332 (Claude Code)" : "2.4.3"); return; }
        if (Arrays.asList(args).contains("auth")) { System.out.println("{\"loggedIn\":true,\"authMethod\":\"fixture\"}"); return; }
        if (provider.equals("claude")) claude(args, scenario); else opencode(scenario);
    }
    static void claude(String[] args, String scenario) throws Exception {
        JsonNode initialize = read();
        ObjectNode response = object().put("type", "control_response");
        response.putObject("response").put("subtype", "success").put("request_id", initialize.path("request_id").asText())
                .putObject("response").put("hook_on_failure_supported", !scenario.equals("unsafe-hooks")).put("hooks_applied", true);
        send(response);
        if (scenario.equals("blocked-input")) { Thread.sleep(60000); return; }
        JsonNode prompt = read(); if (prompt == null) return;
        String session = prompt.path("session_id").asText();
        if (scenario.startsWith("images")) recordImages(prompt.path("message").path("content"), true);
        ObjectNode system = object().put("type", "system").put("subtype", "init").put("session_id", session)
                .put("cwd", Path.of("").toAbsolutePath().toString()).put("permissionMode", "default");
        system.putArray("tools").add("Read").add("Edit").add("Write").add("Grep");
        system.putArray("mcp_servers"); send(system);
        if (scenario.equals("crash")) return;
        if (scenario.equals("wait")) { while (read() != null) { } return; }
        String path = scenario.equals("escape") ? Path.of("../outside.txt").toAbsolutePath().normalize().toString() : "result.txt";
        ObjectNode toolInput = object().put("file_path", path).put("content", "verified\n");
        ObjectNode hook = object().put("type", "control_request").put("request_id", "hook-1");
        hook.putObject("request").put("subtype", "hook_callback").put("callback_id", "execvori_workspace_guard")
                .putObject("input").put("hook_event_name", "PreToolUse").put("tool_name", "Write").set("tool_input", toolInput);
        send(hook);
        JsonNode guarded = read();
        if (guarded == null) return;
        if ("deny".equals(guarded.path("response").path("response").path("hookSpecificOutput").path("permissionDecision").asText())) {
            result(session, true); while (read() != null) { } return;
        }
        ObjectNode assistant = object().put("type", "assistant").put("session_id", session);
        assistant.putObject("message").putArray("content").addObject().put("type", "tool_use").put("id", "tool-1").put("name", "Write").set("input", toolInput);
        send(assistant);
        ObjectNode permission = object().put("type", "control_request").put("request_id", "permission-1");
        permission.putObject("request").put("subtype", "can_use_tool").put("tool_name", "Write").put("tool_use_id", "tool-1").set("input", toolInput);
        send(permission);
        JsonNode decision = read(); if (decision == null) return;
        boolean allowed = "allow".equals(decision.path("response").path("response").path("behavior").asText());
        if (allowed) Files.writeString(Path.of(path), "verified\n");
        ObjectNode output = object().put("type", "user").put("session_id", session);
        output.putObject("message").putArray("content").addObject().put("type", "tool_result").put("tool_use_id", "tool-1")
                .put("is_error", !allowed).put("content", allowed ? "wrote result.txt" : "denied");
        send(output);
        result(scenario.equals("wrong-session") ? "wrong" : session, !allowed);
        while (read() != null) { }
    }
    static void result(String session, boolean failed) {
        send(object().put("type", "result").put("subtype", "success").put("is_error", failed).put("session_id", session));
    }
    static void opencode(String scenario) throws Exception {
        for (JsonNode request; (request = read()) != null;) {
            String method = request.path("method").asText();
            ObjectNode result = object();
            if (method.equals("initialize")) {
                result.put("protocolVersion", 1).putObject("agentInfo").put("name", "OpenCode").put("version", "2.4.3");
                if (scenario.startsWith("images")) {
                    var capabilities = result.putObject("agentCapabilities").putObject("promptCapabilities");
                    switch (scenario) {
                        case "images-no-capability" -> { }
                        case "images-false-capability" -> capabilities.put("image", false);
                        case "images-invalid-capability" -> capabilities.put("image", "true");
                        default -> capabilities.put("image", true);
                    }
                }
            } else if (method.equals("session/new")) {
                if (scenario.startsWith("images")) Files.writeString(Path.of("fixture-session-created"), "yes");
                JsonNode config = JsonProcess.JSON.readTree(System.getenv("OPENCODE_CONFIG_CONTENT"));
                JsonNode options = config.path("plugins").get(config.path("plugins").size() - 1).path("options");
                if (!scenario.equals("missing-guard") && !scenario.equals("images-missing-guard")) Files.writeString(Path.of(options.path("proof").asText()), object()
                        .put("root", options.path("root").asText()).put("nonce", options.path("nonce").asText()).put("guardVersion", 2).toString());
                result.put("sessionId", "session-1");
            } else if (method.equals("session/set_config_option")) {
                result.putArray("configOptions").addObject().put("id", request.path("params").path("configId").asText())
                        .put("currentValue", request.path("params").path("value").asText());
            } else if (method.equals("session/prompt")) {
                if (scenario.startsWith("images")) recordImages(request.path("params").path("prompt"), false);
                if (scenario.equals("crash")) return;
                if (scenario.equals("wait")) { while (read() != null) { } return; }
                ObjectNode call = object().put("toolCallId", "tool-1").put("name", "write").put("kind", "edit").put("status", "pending").put("title", "result.txt");
                String path = scenario.equals("escape") ? Path.of("../outside.txt").toAbsolutePath().normalize().toString() : Path.of("result.txt").toAbsolutePath().toString();
                call.putArray("content").addObject().put("type", "diff").put("path", path).putNull("oldText").put("newText", "verified\n");
                notifyUpdate(call.deepCopy().put("sessionUpdate", "tool_call"));
                ObjectNode ask = object().put("jsonrpc", "2.0").put("id", 100).put("method", "session/request_permission");
                ObjectNode params = ask.putObject("params").put("sessionId", "session-1"); params.set("toolCall", call);
                params.putArray("options").addObject().put("optionId", "once").put("kind", "allow_once");
                params.withArray("options").addObject().put("optionId", "reject").put("kind", "reject_once");
                send(ask);
                JsonNode decision = read(); if (decision == null) return;
                boolean allowed = "once".equals(decision.path("result").path("outcome").path("optionId").asText());
                if (allowed) Files.writeString(Path.of(path), "verified\n");
                notifyUpdate(call.deepCopy().put("sessionUpdate", "tool_call_update").put("status", allowed ? "completed" : "failed"));
                result.put("stopReason", "end_turn");
            }
            ObjectNode response = object().put("jsonrpc", "2.0"); response.set("id", request.path("id")); response.set("result", result);
            send(response);
        }
    }
    private static void recordImages(JsonNode blocks, boolean claude) throws Exception {
        if (!blocks.isArray() || blocks.size() < 2 || !"text".equals(blocks.get(0).path("type").asText()))
            throw new IllegalArgumentException("Expected structured image input");
        var proof = object().put("text", blocks.get(0).path("text").asText());
        var images = proof.putArray("images");
        for (int index = 1; index < blocks.size(); index++) {
            JsonNode block = blocks.get(index);
            if (!"image".equals(block.path("type").asText())) throw new IllegalArgumentException("Expected image");
            JsonNode payload = claude ? block.path("source") : block;
            if (claude && !"base64".equals(payload.path("type").asText())) throw new IllegalArgumentException("Expected inline base64");
            byte[] bytes = java.util.Base64.getDecoder().decode(payload.path("data").asText());
            String digest = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
            images.addObject().put("sha256", digest).put("size", bytes.length)
                    .put("mime", payload.path(claude ? "media_type" : "mimeType").asText());
        }
        Files.writeString(Path.of("fixture-image-receipt.json"), proof.toString());
    }
    static void notifyUpdate(ObjectNode update) {
        ObjectNode notification = object().put("jsonrpc", "2.0").put("method", "session/update");
        notification.putObject("params").put("sessionId", "session-1").set("update", update); send(notification);
    }
}
