package io.execvori.runtime.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Restricts optional integrations without replacing Codex home, auth, provider or managed requirements. */
final class IsolationPolicy {
    private static final List<String> DISABLED_FEATURES = List.of("apps", "plugins", "remote_plugin", "hooks",
            "skill_search", "skill_mcp_dependency_install", "browser_use", "browser_use_external", "computer_use",
            "image_generation", "multi_agent", "multi_agent_v2");

    static List<String> startupArguments() {
        List<String> arguments = new ArrayList<>();
        for (String feature : DISABLED_FEATURES) {
            arguments.add("-c"); arguments.add("features." + feature + "=false");
        }
        for (String value : List.of("web_search=\"disabled\"", "skills.bundled.enabled=false",
                "skills.include_instructions=false", "notify=[]", "allow_login_shell=false")) {
            arguments.add("-c"); arguments.add(value);
        }
        return arguments;
    }

    static ObjectNode threadConfig(JsonNode config, JsonNode skillList, Path workspace) {
        for (String feature : DISABLED_FEATURES) {
            // Older servers may omit a disabled optional feature, but cannot report it enabled.
            JsonNode value = config.path("features").path(feature);
            if (!value.isMissingNode() && (!value.isBoolean() || value.asBoolean())) {
                throw new ProtocolException("Codex could not disable an unsupported integration feature");
            }
        }
        if (!"disabled".equals(config.path("web_search").asText())) {
            throw new ProtocolException("Codex web search must be disabled before execution");
        }
        ObjectNode overrides = JsonRpcProcess.JSON.createObjectNode();
        ObjectNode features = overrides.putObject("features");
        DISABLED_FEATURES.forEach(feature -> features.put(feature, false));
        overrides.put("web_search", "disabled");
        overrides.put("allow_login_shell", false);
        overrides.putArray("notify");
        ObjectNode workspacePolicy = overrides.putObject("sandbox_workspace_write");
        workspacePolicy.putArray("writable_roots").add(workspace.toString());
        workspacePolicy.put("network_access", false);
        workspacePolicy.put("exclude_tmpdir_env_var", true);
        workspacePolicy.put("exclude_slash_tmp", true);
        ObjectNode servers = overrides.putObject("mcp_servers");
        JsonNode configuredServers = config.path("mcp_servers");
        if (!configuredServers.isMissingNode() && !configuredServers.isObject()) {
            throw new ProtocolException("Codex returned an unsupported MCP configuration shape");
        }
        if (configuredServers.size() > 1024) throw new ProtocolException("Codex MCP configuration exceeds the adapter limit");
        configuredServers.fieldNames().forEachRemaining(name -> servers.putObject(name).put("enabled", false));
        ObjectNode skills = overrides.putObject("skills");
        skills.putObject("bundled").put("enabled", false);
        skills.put("include_instructions", false);
        ArrayNode disabledSkills = skills.putArray("config");
        JsonNode entries = skillList.path("data");
        if (!entries.isArray()) throw new ProtocolException("Codex did not return a skill inventory");
        int count = 0;
        for (JsonNode entry : entries) {
            if (!workspace.toString().equals(entry.path("cwd").asText()) || !entry.path("skills").isArray()) {
                throw new ProtocolException("Codex returned skills for a different workspace");
            }
            if (entry.path("errors").size() != 0) throw new ProtocolException("Codex could not completely inspect inherited skills");
            for (JsonNode skill : entry.path("skills")) {
                if (++count > 2048) throw new ProtocolException("Codex skill inventory exceeds the adapter limit");
                String path = skill.path("path").asText();
                if (path.isBlank() || !Path.of(path).isAbsolute()) throw new ProtocolException("Codex returned an unsupported skill path");
                disabledSkills.addObject().put("path", path).put("enabled", false);
            }
        }
        return overrides;
    }

    static ObjectNode sandbox(Path workspace) {
        ObjectNode policy = JsonRpcProcess.JSON.createObjectNode();
        policy.put("type", "workspaceWrite");
        policy.putArray("writableRoots").add(workspace.toString());
        policy.put("networkAccess", false);
        policy.put("excludeTmpdirEnvVar", true);
        policy.put("excludeSlashTmp", true);
        return policy;
    }

    static void verifyThread(JsonNode result, Path workspace, JsonNode configuredReviewer) {
        if (!workspace.toString().equals(result.path("cwd").asText())
                || !"on-request".equals(result.path("approvalPolicy").asText())) {
            throw new ProtocolException("Codex did not retain the requested workspace and approval policy");
        }
        JsonNode sandbox = result.path("sandbox");
        if (!"workspaceWrite".equals(sandbox.path("type").asText())
                || !sandbox.path("networkAccess").isBoolean() || sandbox.path("networkAccess").asBoolean()
                || !sandbox.path("excludeTmpdirEnvVar").asBoolean() || !sandbox.path("excludeSlashTmp").asBoolean()
                || !sandbox.path("writableRoots").isArray()) {
            throw new ProtocolException("Codex did not retain the required workspace sandbox");
        }
        for (JsonNode root : sandbox.path("writableRoots")) {
            if (!root.isTextual() || !workspace.toString().equals(root.asText())) {
                throw new ProtocolException("Codex granted an additional writable root");
            }
        }
        if (!configuredReviewer.isMissingNode() && !configuredReviewer.isNull()
                && !configuredReviewer.equals(result.path("approvalsReviewer"))) {
            throw new ProtocolException("Codex changed the configured approval reviewer");
        }
    }

    static void verifyMcpStatus(JsonNode response) {
        if (!response.path("data").isArray() || !response.path("nextCursor").isNull()) {
            throw new ProtocolException("Codex did not return a complete MCP isolation status");
        }
        for (JsonNode server : response.path("data")) {
            if (!"disabled".equals(server.path("runtimeStatus").asText())) {
                throw new ProtocolException("An inherited MCP server remains enabled; execution refused");
            }
        }
    }

    static boolean contains(Path workspace, String value) {
        try {
            if (value == null || value.isBlank()) return false;
            Path path = Path.of(value);
            if (!path.isAbsolute()) path = workspace.resolve(path);
            path = path.normalize();
            if (!path.startsWith(workspace)) return false;
            Path existing = path;
            while (existing != null && !Files.exists(existing, java.nio.file.LinkOption.NOFOLLOW_LINKS)) existing = existing.getParent();
            return existing != null && existing.toRealPath().startsWith(workspace);
        } catch (IOException | RuntimeException invalid) {
            return false;
        }
    }
}
