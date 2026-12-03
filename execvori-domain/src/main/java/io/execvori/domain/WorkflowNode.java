package io.execvori.domain;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Current node assignment. Every replaced immutable attempt remains in append-only workflow history. */
public record WorkflowNode(String key, UUID sessionId, UUID projectId, UUID runId, List<String> dependsOn,
                           String workspace, String branch, String baseCommit, RunState runState, String runtimeId) {
    public WorkflowNode {
        WorkflowNodeInput.requireKey(key);
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(runState, "runState");
        Objects.requireNonNull(runtimeId, "runtimeId");
        dependsOn = List.copyOf(dependsOn);
        if (!Path.of(workspace).isAbsolute() || branch == null || branch.isBlank()
                || baseCommit == null || !baseCommit.matches("[a-f0-9]{40}|[a-f0-9]{64}")) {
            throw new IllegalArgumentException("Node requires an absolute workspace, branch and exact base commit");
        }
    }
}
