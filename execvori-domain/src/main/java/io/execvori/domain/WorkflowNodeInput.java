package io.execvori.domain;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Explicit local graph input; a dependency orders execution and never grants file access. */
public record WorkflowNodeInput(String key, UUID sessionId, String prompt, String scenario, List<String> dependsOn) {
    public WorkflowNodeInput {
        requireKey(key);
        Objects.requireNonNull(sessionId, "sessionId");
        if (prompt == null || prompt.isBlank() || prompt.length() > 16_384) {
            throw new IllegalArgumentException("Node prompt must contain 1..16384 UTF-16 code units and not be blank");
        }
        scenario = scenario == null ? "normal" : scenario;
        if (!Set.of("normal", "approval", "wait").contains(scenario)) {
            throw new IllegalArgumentException("Node scenario must be normal, approval or wait");
        }
        dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
        if (dependsOn.size() > 127 || new HashSet<>(dependsOn).size() != dependsOn.size()) {
            throw new IllegalArgumentException("Node dependencies must be distinct and bounded");
        }
        for (String dependency : dependsOn) {
            requireKey(dependency);
            if (key.equals(dependency)) throw new IllegalArgumentException("A node cannot depend on itself");
        }
    }

    public static void requireKey(String key) {
        if (key == null || !key.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) {
            throw new IllegalArgumentException("Node key must contain 1..64 ASCII letters, digits, '.', '_' or '-' and start with a letter or digit");
        }
    }
}
