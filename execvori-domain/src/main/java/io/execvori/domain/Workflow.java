package io.execvori.domain;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Durable local DAG snapshot. Finished execution still requires independent result review. */
public record Workflow(UUID id, UUID projectId, String name, int maxConcurrency, State state,
                       List<WorkflowNode> nodes, Instant createdAt, Instant updatedAt, String problem) {
    public enum State { RUNNING, PAUSED, FAILED, CANCELING, CANCELED, REVIEW_REQUIRED }

    public Workflow {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        requireMetadata(name, maxConcurrency, nodes.size());
        nodes = List.copyOf(nodes);
        if (updatedAt.isBefore(createdAt)) throw new IllegalArgumentException("Workflow timestamps cannot move backwards");
        validateGraph(nodes.stream().collect(java.util.stream.Collectors.toMap(WorkflowNode::key,
                WorkflowNode::dependsOn, (a, b) -> { throw new IllegalArgumentException("Duplicate node key"); }, java.util.LinkedHashMap::new)));
        if (nodes.stream().map(WorkflowNode::sessionId).distinct().count() != nodes.size()
                || nodes.stream().map(WorkflowNode::projectId).distinct().count() != nodes.size()
                || nodes.stream().map(WorkflowNode::runId).distinct().count() != nodes.size()) {
            throw new IllegalArgumentException("Each node requires a distinct session, project and attempt");
        }
    }

    public static void requireMetadata(String name, int maxConcurrency, int size) {
        if (name == null || name.isBlank() || name.length() > 256) throw new IllegalArgumentException("Workflow name must contain 1..256 characters");
        if (size < 1 || size > 128) throw new IllegalArgumentException("A workflow must contain 1..128 nodes");
        if (maxConcurrency < 1 || maxConcurrency > 256) throw new IllegalArgumentException("Workflow concurrency must be 1..256");
    }

    public static void validateInputs(String name, int maxConcurrency, List<WorkflowNodeInput> nodes) {
        Objects.requireNonNull(nodes, "nodes");
        requireMetadata(name, maxConcurrency, nodes.size());
        Map<String, List<String>> graph = new java.util.LinkedHashMap<>();
        Set<UUID> sessions = new HashSet<>();
        for (WorkflowNodeInput node : nodes) {
            Objects.requireNonNull(node, "node");
            if (graph.putIfAbsent(node.key(), node.dependsOn()) != null) throw new IllegalArgumentException("Duplicate node key");
            if (!sessions.add(node.sessionId())) throw new IllegalArgumentException("Each node requires a distinct session");
        }
        validateGraph(graph);
    }

    private static void validateGraph(Map<String, List<String>> graph) {
        Map<String, Integer> remaining = new HashMap<>();
        Map<String, List<String>> followers = new HashMap<>();
        for (var node : graph.entrySet()) {
            WorkflowNodeInput.requireKey(node.getKey());
            if (new HashSet<>(node.getValue()).size() != node.getValue().size()) throw new IllegalArgumentException("Duplicate dependency");
            remaining.put(node.getKey(), node.getValue().size());
            for (String dependency : node.getValue()) {
                if (!graph.containsKey(dependency)) throw new IllegalArgumentException("Unknown dependency: " + dependency);
                if (dependency.equals(node.getKey())) throw new IllegalArgumentException("A node cannot depend on itself");
                followers.computeIfAbsent(dependency, ignored -> new ArrayList<>()).add(node.getKey());
            }
        }
        var ready = new java.util.ArrayDeque<String>();
        remaining.forEach((key, count) -> { if (count == 0) ready.add(key); });
        int seen = 0;
        while (!ready.isEmpty()) {
            String key = ready.remove(); ++seen;
            for (String follower : followers.getOrDefault(key, List.of())) {
                if (remaining.compute(follower, (ignored, count) -> count - 1) == 0) ready.add(follower);
            }
        }
        if (seen != graph.size()) throw new IllegalArgumentException("Workflow dependency graph contains a cycle");
    }
}
