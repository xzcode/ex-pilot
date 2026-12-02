package io.execvori.runtime.spi;

import java.util.List;
import java.util.Objects;

/** Local metadata preview only: no source bodies, credentials, process start or remote discovery. */
public record RuntimeContextView(String runtimeId, boolean supported, String workspace, String snapshotSha256,
                                 List<InstructionSource> instructions, List<SkillSource> skills,
                                 List<McpServer> mcpServers, List<String> precedence, String boundary) {
    public RuntimeContextView {
        Objects.requireNonNull(runtimeId, "runtimeId");
        Objects.requireNonNull(workspace, "workspace");
        Objects.requireNonNull(snapshotSha256, "snapshotSha256");
        instructions = List.copyOf(Objects.requireNonNull(instructions, "instructions"));
        skills = List.copyOf(Objects.requireNonNull(skills, "skills"));
        mcpServers = List.copyOf(Objects.requireNonNull(mcpServers, "mcpServers"));
        precedence = List.copyOf(Objects.requireNonNull(precedence, "precedence"));
        Objects.requireNonNull(boundary, "boundary");
    }

    public record InstructionSource(String path, String scope, String sha256) {
        public InstructionSource { Objects.requireNonNull(path); Objects.requireNonNull(scope); Objects.requireNonNull(sha256); }
    }

    public record SkillSource(String name, String version, String description, String path, String sha256) {
        public SkillSource {
            Objects.requireNonNull(name); Objects.requireNonNull(version); Objects.requireNonNull(description);
            Objects.requireNonNull(path); Objects.requireNonNull(sha256);
        }
    }

    /** Tool names are an operator allowlist, not a claim that discovery has succeeded. */
    public record McpServer(String id, List<String> allowedTools, List<String> environmentNames, String transport) {
        public McpServer {
            Objects.requireNonNull(id); Objects.requireNonNull(transport);
            allowedTools = List.copyOf(Objects.requireNonNull(allowedTools));
            environmentNames = List.copyOf(Objects.requireNonNull(environmentNames));
        }
    }

    public static RuntimeContextView unsupported(String runtimeId, String workspace, String reason) {
        return new RuntimeContextView(runtimeId, false, workspace, "", List.of(), List.of(), List.of(), List.of(), reason);
    }
}
