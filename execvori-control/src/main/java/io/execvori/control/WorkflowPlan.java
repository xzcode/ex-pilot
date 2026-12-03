package io.execvori.control;

import io.execvori.control.store.IdempotencyRequest;
import io.execvori.domain.Workflow;
import io.execvori.domain.WorkflowNodeInput;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.nio.charset.StandardCharsets;

/** Review-only model decomposition and operator-bounded allocation; it is never execution authority. */
public record WorkflowPlan(UUID projectId, UUID sourceRunId, String sourceSha256, String name,
                           int maxConcurrency, String sha256, List<WorkflowNodeInput> nodes,
                           List<Assignment> assignments) {
    public static final int MAX_SUBMISSION_BYTES = 60_000;
    public record Assignment(String key, UUID sessionId, String runtimeId, String reason) { }

    public WorkflowPlan {
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(sourceRunId, "sourceRunId");
        if (sourceSha256 == null || !sourceSha256.matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("The planner output requires a SHA-256 identity");
        nodes = List.copyOf(nodes);
        assignments = List.copyOf(assignments);
        Workflow.validateInputs(name, maxConcurrency, nodes);
        if (nodes.stream().anyMatch(node -> !"normal".equals(node.scenario())))
            throw new IllegalArgumentException("Generated tasks use the normal runtime scenario");
        String exact = fingerprint(projectId, sourceRunId, sourceSha256, name, maxConcurrency, nodes);
        if (sha256 == null) sha256 = exact;
        else if (!exact.equals(sha256)) throw new IllegalArgumentException("The reviewed collaboration plan SHA-256 does not match its contents");
        if (submissionBytes(projectId, sourceRunId, sourceSha256, name, maxConcurrency, sha256, nodes) > MAX_SUBMISSION_BYTES)
            throw new IllegalArgumentException("The generated assignment exceeds the 60000-byte reviewed submission limit; ask the planner for fewer or shorter tasks");
    }

    /** Exact compact UTF-8 JSON size, including escaping, fits the server's existing 64 KiB request bound. */
    private static int submissionBytes(UUID projectId, UUID sourceRunId, String sourceSha256, String name,
                                       int concurrency, String sha256, List<WorkflowNodeInput> nodes) {
        StringBuilder json = new StringBuilder("{\"projectId\":"); quote(json, projectId.toString());
        json.append(",\"sourceRunId\":"); quote(json, sourceRunId.toString());
        json.append(",\"sourceSha256\":"); quote(json, sourceSha256);
        json.append(",\"name\":"); quote(json, name);
        json.append(",\"maxConcurrency\":").append(concurrency).append(",\"sha256\":"); quote(json, sha256);
        json.append(",\"nodes\":[");
        for (int index = 0; index < nodes.size(); index++) {
            if (index > 0) json.append(',');
            WorkflowNodeInput node = nodes.get(index);
            json.append("{\"key\":"); quote(json, node.key());
            json.append(",\"sessionId\":"); quote(json, node.sessionId().toString());
            json.append(",\"prompt\":"); quote(json, node.prompt());
            json.append(",\"scenario\":"); quote(json, node.scenario());
            json.append(",\"dependsOn\":[");
            for (int dependency = 0; dependency < node.dependsOn().size(); dependency++) {
                if (dependency > 0) json.append(',');
                quote(json, node.dependsOn().get(dependency));
            }
            json.append("]}");
        }
        return json.append("]}").toString().getBytes(StandardCharsets.UTF_8).length;
    }

    private static void quote(StringBuilder output, String value) {
        output.append('"');
        for (int index = 0; index < value.length(); index++) {
            char ch = value.charAt(index);
            switch (ch) {
                case '"' -> output.append("\\\""); case '\\' -> output.append("\\\\");
                case '\b' -> output.append("\\b"); case '\f' -> output.append("\\f"); case '\n' -> output.append("\\n");
                case '\r' -> output.append("\\r"); case '\t' -> output.append("\\t");
                default -> {
                    if (ch < 0x20) output.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) ch));
                    else output.append(ch);
                }
            }
        }
        output.append('"');
    }

    public static String fingerprint(UUID projectId, UUID sourceRunId, String sourceSha256, String name,
                                     int concurrency, List<WorkflowNodeInput> nodes) {
        List<String> parts = new ArrayList<>(List.of("collaboration-plan-v1", sourceRunId.toString(),
                sourceSha256, name, Integer.toString(concurrency), Integer.toString(nodes.size())));
        for (WorkflowNodeInput node : nodes) {
            parts.addAll(List.of(node.key(), node.sessionId().toString(), node.prompt(), node.scenario(),
                    Integer.toString(node.dependsOn().size())));
            parts.addAll(node.dependsOn());
        }
        return IdempotencyRequest.of("start", projectId, "collaboration-plan", parts.toArray(String[]::new)).fingerprint();
    }
}
