package io.execvori.server;

import io.execvori.control.ExecutionService;
import io.execvori.control.WorkflowGitEvidence;
import io.execvori.runtime.nativeapi.WorkspaceFileReview;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestBody;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Set;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** Local console only: workspace-relative text review and explicit conditional save; no provider requests. */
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

    @PostMapping(value = "/text", consumes = MediaType.TEXT_PLAIN_VALUE)
    Mono<WorkspaceFileReview.Text> save(@PathVariable UUID id, @RequestParam String path,
            @RequestHeader("If-Match") String expected, ServerWebExchange exchange) {
        if (!expected.matches("\"[a-f0-9]{64}\"")) throw new IllegalArgumentException("A current quoted file revision is required");
        if (!WorkspaceFileReview.allowsFile(path)) throw new IllegalArgumentException("Choose an ordinary workspace-relative file");
        if (exchange.getRequest().getHeaders().getContentLength() > WorkspaceFileReview.MAX_TEXT_BYTES)
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Text exceeds 256 KiB");
        // Dedicated bounded UTF-8 payload; keep the existing 64 KiB JSON limit unchanged.
        return DataBufferUtils.join(exchange.getRequest().getBody(), WorkspaceFileReview.MAX_TEXT_BYTES)
                .map(buffer -> {
                    try {
                        if (buffer.readableByteCount() > WorkspaceFileReview.MAX_TEXT_BYTES)
                            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Text exceeds 256 KiB");
                        byte[] bytes = new byte[buffer.readableByteCount()];
                        buffer.read(bytes);
                        return bytes;
                    } finally { DataBufferUtils.release(buffer); }
                })
                .defaultIfEmpty(new byte[0])
                .onErrorMap(org.springframework.core.io.buffer.DataBufferLimitException.class,
                        error -> new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Text exceeds 256 KiB"))
                .flatMap(bytes -> blocking(() -> {
                    String content;
                    try {
                        content = java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                                .decode(java.nio.ByteBuffer.wrap(bytes)).toString();
                    } catch (java.nio.charset.CharacterCodingException invalid) {
                        throw new IllegalArgumentException("Text must be valid UTF-8");
                    }
                    return executions.editWorkspace(id, root -> {
                        var result = safely(() -> WorkspaceFileReview.save(root, path,
                                expected.substring(1, expected.length() - 1), content));
                        if (!result.saved()) throw new io.execvori.control.WorktreeConflictException("File revision changed or disappeared; reload before saving");
                        return result.file();
                    });
                }));
    }

    @PostMapping(value = "/entries", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<WorkspaceFileReview.Mutation> mutate(@PathVariable UUID id, @RequestBody JsonNode body) {
        if (body == null || !body.isObject()) throw new IllegalArgumentException("Provide a file operation object");
        String operation = field(body, "operation");
        Set<String> required = switch (operation) {
            case "create", "create-directory" -> Set.of("operation", "directory", "directoryRevision", "name");
            case "copy" -> Set.of("operation", "directory", "directoryRevision", "name", "source", "sourceRevision");
            case "delete-file", "delete-directory" -> Set.of("operation", "path", "revision", "confirmation");
            case "rename-file", "rename-directory" -> Set.of("operation", "path", "revision", "name");
            default -> throw new IllegalArgumentException("Unsupported file operation");
        };
        if (body.size() != required.size() || !required.stream().allMatch(body::has))
            throw new IllegalArgumentException("Unexpected file operation fields");
        required.forEach(key -> field(body, key));
        if (operation.startsWith("delete-") && !field(body, "path").equals(field(body, "confirmation")))
            throw new IllegalArgumentException("Confirm the exact relative path before deleting");
        return blocking(() -> executions.editWorkspace(id, root -> {
            WorkspaceFileReview.Mutation result;
            try {
                result = switch (operation) {
                    case "create" -> WorkspaceFileReview.create(root, field(body, "directory"), field(body, "directoryRevision"), field(body, "name"));
                    case "create-directory" -> WorkspaceFileReview.createDirectory(root, field(body, "directory"), field(body, "directoryRevision"), field(body, "name"));
                    case "rename-file" -> WorkspaceFileReview.renameFile(root, field(body, "path"), field(body, "revision"), field(body, "name"));
                    case "rename-directory" -> WorkspaceFileReview.renameDirectory(root, field(body, "path"), field(body, "revision"), field(body, "name"));
                    case "copy" -> WorkspaceFileReview.copy(root, field(body, "directory"), field(body, "directoryRevision"), field(body, "name"),
                            field(body, "source"), field(body, "sourceRevision"));
                    case "delete-file" -> WorkspaceFileReview.deleteFile(root, field(body, "path"), field(body, "revision"));
                    case "delete-directory" -> WorkspaceFileReview.deleteDirectory(root, field(body, "path"), field(body, "revision"));
                    default -> throw new IllegalArgumentException("Unsupported file operation");
                };
            } catch (java.nio.file.FileAlreadyExistsException exists) {
                throw new io.execvori.control.WorktreeConflictException("Destination already exists; choose a different name");
            } catch (java.nio.file.DirectoryNotEmptyException notEmpty) {
                throw new io.execvori.control.WorktreeConflictException("Only empty directories can be deleted");
            } catch (IOException | java.nio.file.DirectoryIteratorException | UnsupportedOperationException rejected) {
                throw new io.execvori.control.WorktreeConflictException("File operation refused or not confirmed; refresh the directory before retrying");
            }
            if (result == null) throw new io.execvori.control.WorktreeConflictException("The reviewed file or directory changed, disappeared or is not empty; refresh");
            return result;
        }));
    }

    private static String field(JsonNode body, String key) {
        var value = body.path(key);
        if (!value.isTextual() || value.textValue().isBlank() || value.textValue().length() > 4096)
            throw new IllegalArgumentException("A nonblank bounded " + key + " is required");
        return value.textValue();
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
        return blocking(() -> executions.inspectWorkspace(id, root -> captureDiff(root, path)));
    }

    @PostMapping(value = "/git/index", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Diff> editIndex(@PathVariable UUID id, @RequestBody JsonNode body) {
        if (body == null || !body.isObject() || body.size() != 3
                || !body.has("operation") || !body.has("path") || !body.has("reviewRevision"))
            throw new IllegalArgumentException("Provide only operation, path and reviewRevision");
        String operation = field(body, "operation"), path = field(body, "path"), revision = field(body, "reviewRevision");
        if (!Set.of("stage", "unstage").contains(operation) || !revision.matches("[a-f0-9]{64}")
                || !WorkspaceFileReview.allowsMutation(path))
            throw new IllegalArgumentException("Choose a reviewed ordinary file and a supported index operation");
        return blocking(() -> executions.editWorkspace(id, root -> {
            Diff before = captureDiff(root, path);
            if (!before.reviewRevision().equals(revision))
                throw new io.execvori.control.WorktreeConflictException("The reviewed Git change is stale; refresh");
            var expected = new WorkflowGitEvidence.ReviewFile(before.head(), before.committed(), before.staged());
            var working = new WorkflowGitEvidence.ReviewRevision(before.working().present(), before.working().mode(), before.working().content());
            WorkflowGitEvidence.ReviewFile updated = WorkflowGitEvidence.editReviewedIndex(root, path, expected, working,
                    operation, WorkspaceFileReview.MAX_TEXT_BYTES, () -> {
                        var latest = safely(() -> WorkspaceFileReview.read(root, path, true));
                        if (!before.working().equals(latest))
                            throw new io.execvori.control.WorktreeConflictException("The working file changed; inspect Git status before retrying");
                    });
            return makeDiff(path, updated, before.working());
        }));
    }

    private static Diff captureDiff(java.nio.file.Path root, String path) {
        if (!WorkspaceFileReview.allowsFile(path)) throw new IllegalArgumentException("Choose an ordinary workspace-relative file");
        var working = safely(() -> WorkspaceFileReview.read(root, path, true));
        var revisions = WorkflowGitEvidence.reviewFile(root, path, WorkspaceFileReview.MAX_TEXT_BYTES);
        var after = safely(() -> WorkspaceFileReview.read(root, path, true));
        if (!working.equals(after)) throw new io.execvori.control.WorktreeConflictException("Working file changed during review; refresh");
        if (!working.present() && !revisions.committed().present() && !revisions.staged().present())
            throw new IllegalArgumentException("No current or recorded file exists at the selected path");
        return makeDiff(path, revisions, after);
    }

    private static Diff makeDiff(String path, WorkflowGitEvidence.ReviewFile revisions, WorkspaceFileReview.Text working) {
        try {
            var hash = java.security.MessageDigest.getInstance("SHA-256");
            var head = revisions.committed();
            var index = revisions.staged();
            for (String field : List.of(path, revisions.head(), Boolean.toString(head.present()), head.mode(), head.content(),
                    Boolean.toString(index.present()), index.mode(), index.content(), Boolean.toString(working.present()), working.revision())) {
                byte[] bytes = field.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                hash.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());
                hash.update(bytes);
            }
            return new Diff(path, revisions.head(), head, index, working,
                    java.util.HexFormat.of().formatHex(hash.digest()), WorkspaceFileReview.allowsMutation(path));
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    record Changes(String head, List<WorkflowGitEvidence.ReviewChange> changes, boolean truncated) { }
    record Diff(String path, String head, WorkflowGitEvidence.ReviewRevision committed,
                WorkflowGitEvidence.ReviewRevision staged, WorkspaceFileReview.Text working,
                String reviewRevision, boolean indexEditable) { }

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
