package io.execvori.server;

import io.execvori.control.ExecutionService;
import io.execvori.control.WorkflowGitEvidence;
import io.execvori.runtime.nativeapi.WorkspaceFileReview;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** Local console only. Paths are workspace-relative; no execution, writes or provider requests. */
@RestController
@RequestMapping(value = "/api/v1/projects/{id}/files", produces = MediaType.APPLICATION_JSON_VALUE)
class WorkspaceFileReviewController {
    private final ExecutionService executions;
    WorkspaceFileReviewController(ExecutionService executions) { this.executions = executions; }

    @GetMapping
    Mono<WorkspaceFileReview.Directory> directory(@PathVariable UUID id, @RequestParam(defaultValue = ".") String path) {
        return blocking(() -> executions.inspectWorkspace(id, root -> safely(() -> WorkspaceFileReview.list(root, path))));
    }

    @GetMapping("/text")
    Mono<WorkspaceFileReview.Text> text(@PathVariable UUID id, @RequestParam String path) {
        return blocking(() -> executions.inspectWorkspace(id, root -> safely(() -> WorkspaceFileReview.read(root, path, false))));
    }

    @GetMapping("/git/changes")
    Mono<Changes> changes(@PathVariable UUID id) {
        return blocking(() -> executions.inspectWorkspace(id, root -> {
            // Establish the secure workspace support boundary even if Git itself is installed.
            safely(() -> WorkspaceFileReview.list(root, "."));
            var value = WorkflowGitEvidence.reviewChanges(root);
            var visible = value.changes().stream().filter(item -> WorkspaceFileReview.allowsFile(item.path())).toList();
            return new Changes(value.head(), visible.stream().limit(500).toList(), visible.size() > 500);
        }));
    }

    @GetMapping("/git/diff")
    Mono<Diff> diff(@PathVariable UUID id, @RequestParam String path) {
        return blocking(() -> executions.inspectWorkspace(id, root -> {
            if (!WorkspaceFileReview.allowsFile(path))
                throw new IllegalArgumentException("Choose an ordinary workspace-relative file");
            var working = safely(() -> WorkspaceFileReview.read(root, path, true));
            var revisions = WorkflowGitEvidence.reviewFile(root, path, WorkspaceFileReview.MAX_TEXT_BYTES);
            var after = safely(() -> WorkspaceFileReview.read(root, path, true));
            if (!working.equals(after)) throw new io.execvori.control.WorktreeConflictException("Working file changed during review; refresh");
            if (!working.present() && !revisions.committed().present() && !revisions.staged().present())
                throw new IllegalArgumentException("No current or recorded file exists at the selected path");
            return new Diff(path, revisions.head(), revisions.committed(), revisions.staged(), after);
        }));
    }

    record Changes(String head, List<WorkflowGitEvidence.ReviewChange> changes, boolean truncated) { }
    record Diff(String path, String head, WorkflowGitEvidence.ReviewRevision committed,
                WorkflowGitEvidence.ReviewRevision staged, WorkspaceFileReview.Text working) { }

    private static <T> T safely(IoOperation<T> operation) {
        try { return operation.read(); }
        catch (IOException | java.nio.file.DirectoryIteratorException | UnsupportedOperationException invalid) {
            // Do not expose absolute paths or filesystem exception details to the UI.
            throw new IllegalArgumentException("Preview requires secure directory access and ordinary, bounded UTF-8 workspace files; protected, linked, binary or inaccessible files are unavailable");
        }
    }

    @FunctionalInterface private interface IoOperation<T> { T read() throws IOException; }
    private static <T> Mono<T> blocking(Callable<T> action) { return Mono.fromCallable(action).subscribeOn(Schedulers.boundedElastic()); }
}
