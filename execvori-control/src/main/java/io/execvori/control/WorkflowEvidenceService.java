package io.execvori.control;

import io.execvori.control.store.ExecutionStore;
import io.execvori.control.store.WorkflowEvidence;
import io.execvori.domain.RunArtifact;
import io.execvori.domain.Workflow;
import io.execvori.domain.WorkflowNode;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.RuntimeEvent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Captures bounded Git observations and committed runtime evidence; never merges or certifies model claims. */
public final class WorkflowEvidenceService {
    private static final int MAX_REPORT_BYTES = 2 * 1024 * 1024;
    private static final int MAX_EVENTS_PER_NODE = 20_000;
    private final ExecutionService executions;
    private final ExecutionStore store;

    public WorkflowEvidenceService(ExecutionService executions, ExecutionStore store) {
        this.executions = Objects.requireNonNull(executions, "executions");
        this.store = Objects.requireNonNull(store, "store");
    }

    /** Only reads the latest retained report. No Git process or workspace read occurs. */
    public WorkflowEvidence evidence(UUID workflowId) {
        executions.workflow(workflowId);
        return store.findWorkflowEvidence(workflowId).orElse(null);
    }

    /** Retains the exact capture as a historical version after the complete authorized observation succeeds. */
    public WorkflowEvidence capture(UUID workflowId) {
        // The execution service owns the same gate as submission, dispatch and authorization.
        // It revalidates repository/grant/worker identities after this callback. Persistence then
        // records an observation at capturedAt, not a promise that files can never change later.
        WorkflowEvidence captured = executions.withWorkflowEvidence(workflowId, this::observe);
        return store.saveWorkflowEvidence(workflowId, captured.content(), captured.sha256(), captured.createdAt());
    }

    private WorkflowEvidence observe(Workflow workflow) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
        Map<String, WorkflowGitEvidence.Snapshot> snapshots = new LinkedHashMap<>();
        Map<String, List<RuntimeEvent>> tools = new LinkedHashMap<>();
        Map<String, List<RunArtifact>> artifacts = new LinkedHashMap<>();
        for (WorkflowNode node : workflow.nodes()) {
            WorkflowGitEvidence.Snapshot snapshot = WorkflowGitEvidence.snapshot(Path.of(node.workspace()), node.baseCommit(), deadline);
            if (!snapshot.branch().equals("refs/heads/" + node.branch())) {
                throw new WorktreeConflictException("A workflow node changed its recorded branch; inspect the checkout before capturing evidence");
            }
            snapshots.put(node.key(), snapshot);
            tools.put(node.key(), toolEvents(node));
            artifacts.put(node.key(), executions.artifacts(node.runId()));
        }
        List<WorkflowGitEvidence.Overlap> overlaps = WorkflowGitEvidence.overlaps(snapshots);
        // A fresh second observation across the complete graph detects changes while another
        // node's evidence was read. This remains a bounded local observation, not an FS lock.
        for (WorkflowNode node : workflow.nodes()) {
            WorkflowGitEvidence.Snapshot rechecked = WorkflowGitEvidence.snapshot(Path.of(node.workspace()), node.baseCommit(), deadline);
            if (!snapshots.get(node.key()).equals(rechecked)) {
                throw new WorktreeConflictException("A workflow checkout changed during capture; no new report was saved");
            }
        }
        Instant capturedAt = Instant.now();
        String report = report(workflow, capturedAt, snapshots, overlaps, tools, artifacts);
        if (report.getBytes(StandardCharsets.UTF_8).length > MAX_REPORT_BYTES) {
            throw new WorktreeConflictException("Workflow evidence exceeds its 2 MiB retained report budget; no partial report was saved");
        }
        return new WorkflowEvidence(workflow.id(), report, WorkflowGitEvidence.digest(report), capturedAt);
    }

    private List<RuntimeEvent> toolEvents(WorkflowNode node) {
        List<RuntimeEvent> result = new ArrayList<>();
        long after = 0;
        int count = 0;
        while (true) {
            var page = executions.events(node.runId(), after, 1000);
            for (RuntimeEvent event : page.events()) {
                if (++count > MAX_EVENTS_PER_NODE) {
                    throw new WorktreeConflictException("Workflow evidence exceeds its 20,000 retained-event inspection limit per node");
                }
                after = event.sequence();
                if (event.payload() instanceof EventPayload.ToolUpdated) result.add(event);
            }
            if (after >= page.lastSequence()) break;
            if (page.events().isEmpty()) throw new WorktreeConflictException("Committed run evidence could not be read completely");
        }
        return List.copyOf(result);
    }

    private String report(Workflow workflow, Instant at, Map<String, WorkflowGitEvidence.Snapshot> snapshots,
            List<WorkflowGitEvidence.Overlap> overlaps, Map<String, List<RuntimeEvent>> tools,
            Map<String, List<RunArtifact>> artifacts) {
        StringBuilder output = new StringBuilder();
        output.append("# Local multi-agent workflow evidence\n\n")
                .append("- Workflow: ").append(workflow.id()).append("\n")
                .append("- Name: ").append(text(workflow.name())).append("\n")
                .append("- Captured at: ").append(at).append("\n")
                .append("- Scheduling state: ").append(workflow.state()).append("\n")
                .append("- Per-workflow concurrency: ").append(workflow.maxConcurrency()).append("\n")
                .append("- Path overlap review: ").append(overlaps.isEmpty() ? "NO_OVERLAPPING_PATHS_OBSERVED" : "CONFLICT_REVIEW_REQUIRED")
                .append("\n- Overlapping path pairs: ").append(overlaps.size()).append("\n\n")
                .append("This is historical evidence at the capture time. No merge, commit, file overwrite or approval was performed. ")
                .append("A path overlap is a conservative integration warning, not proof of a Git merge conflict. ")
                .append("No observed path overlap does not prove semantic compatibility. Runtime SUCCEEDED means execution finished; ")
                .append("it does not establish independent test success. Model prose is not used as verification evidence.\n\n")
                .append("Each checkout was inspected twice while local dispatch/submission/authorization were held. ")
                .append("External programs can still modify files; this is not an atomic filesystem transaction or hostile-process isolation. ")
                .append("Changed committed, staged, unstaged and non-ignored untracked paths are covered relative to the exact common base. ")
                .append("Renames are represented as old-path deletion and new-path addition. Symlink digests cover link text without reading targets. ")
                .append("Overlap matching normalizes Unicode to NFC and folds case when any checkout reports core.ignorecase=true. ")
                .append("Ignored generated files are inventoried separately and excluded from content hashing and integration overlap checks.\n\n")
                .append("Dependencies establish execution order only. They do not transfer, merge or apply another checkout's code. ")
                .append("An integration checkout and its independent verification remain an explicit operator step.\n\n")
                .append("## Integration overlaps\n\n");
        if (overlaps.isEmpty()) output.append("No overlapping changed paths were observed. Independent integration review remains required.\n\n");
        else {
            output.append("Review the following changes together before integrating them; no winner was selected.\n\n")
                    .append("| First node | Path | Second node | Path |\n| --- | --- | --- | --- |\n");
            for (var overlap : overlaps) output.append("| ").append(text(overlap.firstNode())).append(" | ")
                    .append(text(overlap.firstPath())).append(" | ").append(text(overlap.secondNode())).append(" | ")
                    .append(text(overlap.secondPath())).append(" |\n");
            output.append("\n");
        }
        for (WorkflowNode node : workflow.nodes()) {
            var snapshot = snapshots.get(node.key());
            output.append("## Node ").append(text(node.key())).append("\n\n")
                    .append("- Run: ").append(node.runId()).append("\n")
                    .append("- Session: ").append(node.sessionId()).append("\n")
                    .append("- Project: ").append(node.projectId()).append("\n")
                    .append("- Runtime: ").append(text(node.runtimeId())).append("\n")
                    .append("- Run state: ").append(node.runState()).append("\n")
                    .append("- Dependencies: ").append(node.dependsOn().isEmpty() ? "none" : String.join(", ", node.dependsOn())).append("\n")
                    .append("- Workspace: ").append(text(node.workspace())).append("\n")
                    .append("- Branch: ").append(text(node.branch())).append("\n")
                    .append("- Base commit: ").append(node.baseCommit()).append("\n")
                    .append("- Observed HEAD: ").append(snapshot.headCommit()).append("\n")
                    .append("- Git filename case policy: ").append(snapshot.caseInsensitive() ? "case-insensitive" : "case-sensitive").append("\n")
                    .append("- Snapshot SHA-256: ").append(snapshot.sha256()).append("\n")
                    .append("- Git index/status metadata SHA-256: ").append(snapshot.indexAndStatusSha256()).append("\n\n")
                    .append("### Changed paths\n\n");
            if (snapshot.changes().isEmpty()) output.append("No net file changes relative to the common base.\n\n");
            else {
                output.append("| Path | Observed kind | Bytes hashed | Mode | SHA-256 |\n| --- | --- | ---: | --- | --- |\n");
                for (var path : snapshot.changes()) output.append("| ").append(text(path.path())).append(" | ")
                        .append(path.kind()).append(" | ").append(path.bytes()).append(" | ")
                        .append(path.mode()).append(" | ").append(path.sha256()).append(" |\n");
                output.append("\n");
            }
            output.append("### Ignored paths excluded from integration evidence\n\n");
            if (snapshot.ignoredPaths().isEmpty()) output.append("None observed.\n\n");
            else {
                for (String ignored : snapshot.ignoredPaths()) output.append("- ").append(text(ignored)).append("\n");
                output.append("\n");
            }
            output.append("### Retained artifacts\n\n");
            if (artifacts.get(node.key()).isEmpty()) output.append("No retained artifacts. This does not constitute verification.\n\n");
            else {
                output.append("| Artifact ID | Name | Bytes | SHA-256 | Truncated | Provenance |\n| --- | --- | ---: | --- | --- | --- |\n");
                for (RunArtifact artifact : artifacts.get(node.key())) output.append("| ").append(artifact.id()).append(" | ")
                        .append(text(artifact.name())).append(" | ").append(artifact.byteCount()).append(" | ").append(artifact.sha256())
                        .append(" | ").append(artifact.truncated()).append(" | ").append(text(artifact.provenance())).append(" |\n");
                output.append("\nArtifacts retain their original run/event identities and are available through the existing run artifact API.\n\n");
            }
            output.append("### Committed tool observations\n\n")
                    .append("These entries retain source, sequence, exit code (when provided), truncation and output digest. ")
                    .append("An exit code belongs to that reported tool invocation; it is not an independent verifier or a claim that all tests passed.\n\n");
            if (tools.get(node.key()).isEmpty()) output.append("No tool execution evidence was retained for this node.\n\n");
            else {
                output.append("| Sequence / event | Source | Item / tool | Status | Exit code | Output SHA-256 | Truncated |\n| --- | --- | --- | --- | --- | --- | --- |\n");
                for (RuntimeEvent event : tools.get(node.key())) {
                    var tool = (EventPayload.ToolUpdated) event.payload();
                    output.append("| ").append(event.sequence()).append(" / ").append(event.eventId()).append(" | ")
                            .append(text(event.source())).append(" | ").append(text(tool.itemId())).append(" / ").append(text(tool.tool()))
                            .append(" | ").append(text(tool.status())).append(" | ")
                            .append(tool.exitCode() == null ? "not reported" : tool.exitCode()).append(" | ")
                            .append(WorkflowGitEvidence.digest(tool.output())).append(" | ").append(tool.truncated()).append(" |\n");
                }
                output.append("\nFull original tool output remains in the committed run event stream; this report does not include source-file bodies or prompts.\n\n");
            }
            if (output.length() > MAX_REPORT_BYTES) throw new WorktreeConflictException("Workflow evidence exceeded its retained report budget");
        }
        return output.toString();
    }

    private static String text(String value) {
        // The retained report is displayed as text. Escaping also keeps exported Markdown inert
        // when repository paths, runtime metadata or artifact labels contain markup characters.
        if (value.length() > 8192) throw new WorktreeConflictException("Workflow evidence metadata exceeds its retained-field limit");
        StringBuilder safe = new StringBuilder();
        value.codePoints().forEach(code -> {
            if (Character.isISOControl(code) || code == 0x2028 || code == 0x2029) safe.append(' ');
            else if (code == '&') safe.append("&amp;");
            else if (code == '<') safe.append("&lt;");
            else if (code == '>') safe.append("&gt;");
            else if (code == '|') safe.append("&#124;");
            else if (code == '`') safe.append("&#96;");
            else if (code == '[') safe.append("&#91;");
            else if (code == ']') safe.append("&#93;");
            else if (code == '\\') safe.append("&#92;");
            else if (code == '*' || code == '_') safe.append('\\').appendCodePoint(code);
            else safe.appendCodePoint(code);
        });
        return safe.toString();
    }
}
