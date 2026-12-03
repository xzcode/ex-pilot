package io.execvori.control;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Immutable reviewed Git inputs, plus a durable application intent/receipt. No result implies test success. */
public record WorkflowIntegration(UUID id, UUID workflowId, UUID targetProjectId,
        String targetWorkspace, String targetBranch, String baseCommit, String targetHead,
        String targetSnapshotSha256, String targetConfigurationSha256, String resultHead, String sha256,
        State state, List<Source> sources, List<String> changedPaths, List<String> conflicts,
        Instant createdAt, Instant updatedAt, String problem) {
    public enum State { PREVIEWED, CONFLICTED, APPLYING, APPLIED, RECOVERY_REQUIRED, RETIRED }

    public record Source(String key, UUID runId, String workspace, String branch, String headCommit,
                         String snapshotSha256, String configurationSha256, String snapshotCommit,
                         List<String> changedPaths) {
        public Source {
            Objects.requireNonNull(key); Objects.requireNonNull(runId); Objects.requireNonNull(workspace);
            Objects.requireNonNull(branch); commit(headCommit); hash(snapshotSha256); hash(configurationSha256);
            commit(snapshotCommit); changedPaths = List.copyOf(changedPaths);
        }
    }

    public WorkflowIntegration {
        Objects.requireNonNull(id); Objects.requireNonNull(workflowId); Objects.requireNonNull(targetProjectId);
        Objects.requireNonNull(targetWorkspace); Objects.requireNonNull(targetBranch); Objects.requireNonNull(state);
        commit(baseCommit); commit(targetHead); hash(targetSnapshotSha256); hash(targetConfigurationSha256);
        if (resultHead != null) commit(resultHead);
        sources = List.copyOf(sources); changedPaths = List.copyOf(changedPaths); conflicts = List.copyOf(conflicts);
        if (sources.isEmpty() || sources.size() > 128 || changedPaths.size() > 32768 || conflicts.size() > 4096) {
            throw new IllegalArgumentException("Integration inputs exceed their bounded inventory");
        }
        Objects.requireNonNull(createdAt); Objects.requireNonNull(updatedAt);
        if (updatedAt.isBefore(createdAt)) throw new IllegalArgumentException("Integration update predates its preview");
        if (problem != null && problem.length() > 8192) throw new IllegalArgumentException("Integration problem is too large");
        if ((resultHead == null) != !conflicts.isEmpty()) throw new IllegalArgumentException("Conflicted integration has no applicable result commit");
        StringBuilder canonical = new StringBuilder("execvori-workflow-integration-v1");
        for (Object field : List.of(id, workflowId, targetProjectId, targetWorkspace, targetBranch, baseCommit,
                targetHead, targetSnapshotSha256, targetConfigurationSha256, createdAt)) append(canonical, field.toString());
        append(canonical, resultHead == null ? "" : resultHead);
        append(canonical, Integer.toString(sources.size()));
        for (Source source : sources) {
            for (Object field : List.of(source.key(), source.runId(), source.workspace(), source.branch(),
                    source.headCommit(), source.snapshotSha256(), source.configurationSha256(), source.snapshotCommit())) {
                append(canonical, field.toString());
            }
            append(canonical, Integer.toString(source.changedPaths().size()));
            source.changedPaths().forEach(path -> append(canonical, path));
        }
        append(canonical, Integer.toString(changedPaths.size())); changedPaths.forEach(path -> append(canonical, path));
        append(canonical, Integer.toString(conflicts.size())); conflicts.forEach(path -> append(canonical, path));
        String calculated = WorkflowGitEvidence.digest(canonical.toString());
        if (sha256 == null) sha256 = calculated;
        else if (!sha256.equals(calculated)) throw new IllegalArgumentException("Integration plan checksum does not match its immutable inputs");
    }

    public WorkflowIntegration withState(State next, String explanation, Instant now) {
        return new WorkflowIntegration(id, workflowId, targetProjectId, targetWorkspace, targetBranch, baseCommit,
                targetHead, targetSnapshotSha256, targetConfigurationSha256, resultHead, sha256, next,
                sources, changedPaths, conflicts, createdAt, now, explanation);
    }

    public boolean reservesWorkspace() { return state == State.APPLYING || state == State.RECOVERY_REQUIRED; }

    private static void append(StringBuilder output, String value) { output.append(':').append(value.length()).append(':').append(value); }
    private static void commit(String value) {
        if (value == null || !value.matches("[a-f0-9]{40}|[a-f0-9]{64}")) throw new IllegalArgumentException("An exact Git commit is required");
    }
    private static void hash(String value) {
        if (value == null || !value.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("An exact SHA-256 is required");
    }
}
