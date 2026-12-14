package io.execvori.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;
import io.execvori.control.ExecutionService;
import io.execvori.control.store.EventPage;
import io.execvori.control.store.AttachmentStore;
import io.execvori.domain.Approval;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.ManagedWorktree;
import io.execvori.domain.Project;
import io.execvori.domain.RunArtifact;
import io.execvori.domain.Session;
import io.execvori.domain.WorkspaceAuthorization;
import io.execvori.domain.WorkspaceExecutionGuard;
import io.execvori.runtime.spi.RuntimeEvent;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** Transport validation and scheduling; durable lifecycle decisions remain in the control service. */
@RestController
@RequestMapping(value = "/api/v1", produces = MediaType.APPLICATION_JSON_VALUE)
class ExecutionController {
    private static final int STREAM_PAGE_SIZE = 100;
    private final ExecutionService executions;

    ExecutionController(ExecutionService executions) {
        this.executions = executions;
    }

    @GetMapping("/projects")
    Mono<List<ProjectView>> projects(@RequestParam(defaultValue = "100") int limit,
            @RequestParam(defaultValue = "0") long offset) {
        requirePage(limit, offset);
        return blocking(() -> executions.projects(limit, offset).stream().map(ProjectView::of).toList());
    }

    @PostMapping(value = "/projects", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<ProjectView> createProject(@RequestBody JsonNode body) {
        String name = requiredString(body, "name", 256);
        String workspace = requiredString(body, "workspace", 4096);
        return blocking(() -> ProjectView.of(executions.createProject(name, workspace)));
    }

    @GetMapping("/projects/{id}")
    Mono<ProjectView> project(@PathVariable UUID id) {
        return blocking(() -> ProjectView.of(executions.project(id)));
    }

    @GetMapping("/projects/{id}/execution-authorization")
    Mono<WorkspaceAuthorization> workspaceAuthorization(@PathVariable UUID id) {
        return blocking(() -> executions.workspaceAuthorization(id));
    }

    @GetMapping("/projects/{id}/runtime-context")
    Mono<io.execvori.runtime.spi.RuntimeContextView> runtimeContext(@PathVariable UUID id,
            @RequestParam(defaultValue = "native-api") String runtimeId) {
        return blocking(() -> executions.runtimeContext(id, runtimeId));
    }

    @PostMapping(value = "/projects/{id}/execution-authorization", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<WorkspaceAuthorization> authorizeWorkspace(@PathVariable UUID id, @RequestBody JsonNode body) {
        String workspace = requiredString(body, "workspace", 4096);
        JsonNode authorized = body.get("authorized");
        if (authorized == null || !authorized.isBoolean()) {
            throw new IllegalArgumentException("authorized must be a boolean");
        }
        return blocking(() -> executions.authorizeWorkspace(id, workspace, authorized.booleanValue()));
    }

    @PostMapping("/projects/{id}/execution-authorization/revoke")
    Mono<WorkspaceAuthorization> revokeWorkspace(@PathVariable UUID id) {
        return blocking(() -> {
            WorkspaceAuthorization current = executions.workspaceAuthorization(id);
            return executions.authorizeWorkspace(id, current.workspace(), false);
        });
    }

    @GetMapping("/projects/{id}/worktrees")
    Mono<List<io.execvori.control.GitWorktrees.Entry>> worktrees(@PathVariable UUID id) {
        return blocking(() -> executions.worktrees(id));
    }

    @GetMapping("/projects/{id}/managed-worktrees")
    Mono<List<ManagedWorktree>> managedWorktrees(@PathVariable UUID id,
            @RequestParam(defaultValue = "100") int limit, @RequestParam(defaultValue = "0") long offset) {
        requirePage(limit, offset);
        return blocking(() -> executions.managedWorktrees(id, limit, offset));
    }

    @PostMapping(value = "/projects/{id}/managed-worktrees", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<ManagedWorktree> createManagedWorktree(@PathVariable UUID id, @RequestBody JsonNode body) {
        String name = requiredString(body, "name", 256);
        String workspace = requiredString(body, "workspace", 4096);
        String branch = requiredString(body, "branch", 256);
        String baseRef = optionalString(body, "baseRef", "HEAD", 1024);
        String runtime = optionalString(body, "runtimeId", "stub", 100);
        return blocking(() -> executions.createManagedWorktree(id, name, workspace, branch, baseRef, runtime));
    }

    @PostMapping(value = "/projects/{id}/managed-worktrees/{worktreeId}/remove", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<ManagedWorktree> removeManagedWorktree(@PathVariable UUID id, @PathVariable UUID worktreeId, @RequestBody JsonNode body) {
        String confirmed = requiredString(body, "confirmedWorkspace", 4096);
        return blocking(() -> executions.removeManagedWorktree(id, worktreeId, confirmed));
    }

    @PostMapping(value = "/projects/{id}/managed-worktrees/{worktreeId}/reconcile", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<ManagedWorktree> reconcileManagedWorktree(@PathVariable UUID id, @PathVariable UUID worktreeId, @RequestBody JsonNode body) {
        String confirmed = requiredString(body, "confirmedWorkspace", 4096);
        JsonNode stopped = body.get("confirmedStopped");
        if (stopped == null || !stopped.isBoolean() || !stopped.booleanValue()) {
            throw new IllegalArgumentException("confirmedStopped must be true after checking that the interrupted Git operation and its child processes have stopped");
        }
        return blocking(() -> executions.reconcileManagedWorktree(id, worktreeId, confirmed, true));
    }

    @GetMapping("/projects/{id}/execution-guard")
    Mono<Object> executionGuard(@PathVariable UUID id) {
        return blocking(() -> {
            WorkspaceExecutionGuard guard = executions.executionGuard(id);
            return guard == null ? NullNode.getInstance() : guard;
        });
    }

    @PostMapping(value = "/projects/{id}/execution-guard/reconcile", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<WorkspaceExecutionGuard> reconcileWorkspace(@PathVariable UUID id, @RequestBody JsonNode body) {
        UUID runId = uuid(requiredString(body, "runId", 36), "runId");
        JsonNode confirmedStopped = body.get("confirmedStopped");
        if (confirmedStopped == null || !confirmedStopped.isBoolean() || !confirmedStopped.booleanValue()) {
            throw new IllegalArgumentException("confirmedStopped must be true after verifying the provider and its child tools have stopped");
        }
        return blocking(() -> executions.reconcileWorkspace(id, runId, true));
    }

    @GetMapping("/sessions")
    Mono<List<Session>> sessions(@RequestParam UUID projectId, @RequestParam(defaultValue = "100") int limit,
            @RequestParam(defaultValue = "0") long offset) {
        requirePage(limit, offset);
        return blocking(() -> executions.sessions(projectId, limit, offset));
    }

    @PostMapping(value = "/sessions", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Session> createSession(@RequestBody JsonNode body) {
        UUID project = uuid(requiredString(body, "projectId", 36), "projectId");
        String runtime = optionalString(body, "runtimeId", "stub", 100);
        return blocking(() -> executions.createSession(project, runtime));
    }

    @GetMapping("/sessions/{id}")
    Mono<Session> session(@PathVariable UUID id) {
        return blocking(() -> executions.session(id));
    }

    @GetMapping("/runs")
    Mono<List<ManagedRun>> runs(@RequestParam(required = false) UUID sessionId,
            @RequestParam(defaultValue = "100") int limit, @RequestParam(defaultValue = "0") long offset) {
        requirePage(limit, offset);
        return blocking(() -> executions.runs(sessionId, limit, offset));
    }

    @PostMapping(value = "/runs", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<ManagedRun> startRun(@RequestBody JsonNode body,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        UUID session = uuid(requiredString(body, "sessionId", 36), "sessionId");
        String prompt = requiredString(body, "prompt", ControlController.MAX_PROMPT_CHARS);
        String scenario = optionalString(body, "scenario", "normal", 32);
        if (!List.of("normal", "approval", "wait").contains(scenario)) {
            throw new IllegalArgumentException("scenario must be normal, approval or wait");
        }
        JsonNode requested = body.get("attachments");
        List<AttachmentStore.Reference> images = new java.util.ArrayList<>();
        if (requested != null) {
            if (!requested.isArray() || requested.size() > io.execvori.runtime.spi.RunImage.MAX_COUNT)
                throw new IllegalArgumentException("attachments must be an array of up to four reviewed image references");
            for (JsonNode reference : requested) {
                if (!reference.isObject() || reference.size() != 2)
                    throw new IllegalArgumentException("Each attachment requires exactly id and sha256");
                images.add(new AttachmentStore.Reference(uuid(requiredString(reference, "id", 36), "attachment id"),
                        requiredString(reference, "sha256", 64)));
            }
        }
        return blocking(() -> executions.startRun(session, prompt, scenario, idempotencyKey, images));
    }

    @GetMapping("/runs/{id}/attachments")
    Mono<List<AttachmentStore.Metadata>> attachments(@PathVariable UUID id) {
        return blocking(() -> executions.runAttachments(id));
    }

    @GetMapping("/runs/{id}")
    Mono<ManagedRun> run(@PathVariable UUID id) {
        return blocking(() -> executions.run(id));
    }

    @PostMapping("/runs/{id}/cancel")
    Mono<ManagedRun> cancel(@PathVariable UUID id) {
        return blocking(() -> executions.cancel(id));
    }

    @PostMapping("/runs/{id}/retry")
    Mono<ManagedRun> retry(@PathVariable UUID id,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        return blocking(() -> executions.retry(id, idempotencyKey));
    }

    @GetMapping("/runs/{id}/checkpoint")
    Mono<ExecutionService.CheckpointStatus> checkpoint(@PathVariable UUID id) {
        return blocking(() -> executions.checkpoint(id));
    }

    @PostMapping("/runs/{id}/pause")
    Mono<ManagedRun> pause(@PathVariable UUID id) {
        return blocking(() -> executions.pause(id));
    }

    @PostMapping(value = "/runs/{id}/resume", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<ManagedRun> resume(@PathVariable UUID id, @RequestBody JsonNode body,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        JsonNode reviewed = body.get("confirmWorkspaceReviewed");
        if (reviewed == null || !reviewed.isBoolean() || !reviewed.booleanValue()) {
            throw new IllegalArgumentException("confirmWorkspaceReviewed must be true after reviewing the workspace and interrupted work");
        }
        return blocking(() -> executions.resume(id, true, idempotencyKey));
    }

    @GetMapping("/runs/{id}/artifacts")
    Mono<List<RunArtifact>> artifacts(@PathVariable UUID id) {
        return blocking(() -> executions.artifacts(id));
    }

    @GetMapping(value = "/runs/{id}/artifacts/{artifactId}/content", produces = MediaType.TEXT_PLAIN_VALUE)
    Mono<ResponseEntity<String>> artifactContent(@PathVariable UUID id, @PathVariable UUID artifactId) {
        return blocking(() -> ResponseEntity.ok().contentType(new MediaType("text", "plain", java.nio.charset.StandardCharsets.UTF_8))
                .header("X-Content-Type-Options", "nosniff")
                .body(executions.artifactContent(id, artifactId)));
    }

    @GetMapping("/runs/{id}/approvals")
    Mono<List<Approval>> approvals(@PathVariable UUID id) {
        return blocking(() -> executions.approvals(id));
    }

    @PostMapping(value = "/approvals/{id}/decision", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Approval> decide(@PathVariable UUID id, @RequestBody JsonNode body) {
        JsonNode approved = body.get("approved");
        if (approved == null || !approved.isBoolean()) {
            throw new IllegalArgumentException("approved must be a boolean");
        }
        return blocking(() -> executions.decide(id, approved.booleanValue()));
    }

    @GetMapping("/runs/{id}/events")
    Mono<EventPage> events(@PathVariable UUID id, @RequestParam(defaultValue = "0") long after,
            @RequestParam(defaultValue = "100") int limit) {
        requirePage(limit, after);
        return blocking(() -> executions.events(id, after, limit));
    }

    @GetMapping(value = "/runs/{id}/events/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    Flux<ServerSentEvent<RuntimeEvent>> stream(@PathVariable UUID id,
            @RequestParam(defaultValue = "0") long after,
            @RequestHeader(name = "Last-Event-ID", required = false) String lastEventId) {
        requirePage(STREAM_PAGE_SIZE, after);
        long cursor = after;
        if (lastEventId != null) {
            try {
                long headerCursor = Long.parseLong(lastEventId);
                if (headerCursor < 0) {
                    throw new NumberFormatException();
                }
                cursor = Math.max(cursor, headerCursor);
            } catch (NumberFormatException exception) {
                throw new IllegalArgumentException("Last-Event-ID must be a nonnegative event sequence");
            }
        }
        long initialCursor = cursor;
        return Flux.defer(() -> {
            AtomicLong delivered = new AtomicLong(initialCursor);
            AtomicBoolean complete = new AtomicBoolean();
            return Flux.defer(() -> blocking(() -> executions.events(id, delivered.get(), STREAM_PAGE_SIZE))
                    .flatMapMany(page -> {
                        Flux<ServerSentEvent<RuntimeEvent>> batch = Flux.fromIterable(page.events())
                                .map(event -> ServerSentEvent.<RuntimeEvent>builder(event)
                                        .id(Long.toString(event.sequence())).event(event.type().name()).build())
                                .doOnNext(event -> delivered.set(event.data().sequence()));
                        return batch.concatWith(Flux.defer(() -> {
                            complete.set(page.terminal() && delivered.get() >= page.lastSequence());
                            return complete.get() ? Flux.empty()
                                    : Mono.delay(Duration.ofMillis(100)).thenMany(Flux.empty());
                        }));
                    })).repeat(() -> !complete.get());
        });
    }

    private static <T> Mono<T> blocking(Callable<T> operation) {
        return Mono.fromCallable(operation).subscribeOn(Schedulers.boundedElastic());
    }

    private static void requirePage(int limit, long cursor) {
        if (limit < 1 || limit > 1000 || cursor < 0) {
            throw new IllegalArgumentException("limit must be 1..1000 and offset/after must be nonnegative");
        }
    }

    private static String requiredString(JsonNode body, String field, int maximumLength) {
        JsonNode value = body.get(field);
        if (value == null || !value.isTextual() || value.textValue().isBlank()) {
            throw new IllegalArgumentException(field + " must be a non-blank string");
        }
        if (value.textValue().length() > maximumLength) {
            throw new IllegalArgumentException(field + " exceeds its maximum length of " + maximumLength);
        }
        return value.textValue();
    }

    private static String optionalString(JsonNode body, String field, String fallback, int maximumLength) {
        return body.has(field) ? requiredString(body, field, maximumLength) : fallback;
    }

    private static UUID uuid(String value, String field) {
        try {
            UUID id = UUID.fromString(value);
            if (!id.toString().equalsIgnoreCase(value)) {
                throw new IllegalArgumentException();
            }
            return id;
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(field + " must be a UUID");
        }
    }

    /** Filesystem paths round-trip as paths; Jackson's default Path serializer emits file: URIs. */
    record ProjectView(UUID id, String name, String workspace, Instant createdAt) {
        static ProjectView of(Project project) {
            return new ProjectView(project.id(), project.name(), project.workspace().toString(), project.createdAt());
        }
    }
}
