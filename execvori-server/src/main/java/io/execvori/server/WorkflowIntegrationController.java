package io.execvori.server;

import com.fasterxml.jackson.databind.JsonNode;
import io.execvori.control.WorkflowIntegration;
import io.execvori.control.WorkflowIntegrationService;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** Local controller only. Pairing a remote human never grants integration or direct Git mutation. */
@RestController
@RequestMapping(value = "/api/v1/workflows/{workflowId}/integrations", produces = MediaType.APPLICATION_JSON_VALUE)
class WorkflowIntegrationController {
    private final WorkflowIntegrationService service;
    WorkflowIntegrationController(WorkflowIntegrationService service) { this.service = service; }

    @GetMapping
    Mono<List<WorkflowIntegration>> list(@PathVariable UUID workflowId, @RequestParam(defaultValue = "100") int limit,
                                        @RequestParam(defaultValue = "0") long offset) {
        if (limit < 1 || limit > 1000 || offset < 0) throw new IllegalArgumentException("Invalid integration pagination");
        return blocking(() -> service.integrations(workflowId, limit, offset));
    }

    @GetMapping("/{id}")
    Mono<WorkflowIntegration> find(@PathVariable UUID workflowId, @PathVariable UUID id) {
        return blocking(() -> service.integration(workflowId, id));
    }

    @PostMapping(value = "/preview", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<WorkflowIntegration> preview(@PathVariable UUID workflowId, @RequestBody JsonNode body) {
        object(body, Set.of("targetProjectId"));
        UUID target = uuid(body, "targetProjectId");
        return blocking(() -> service.preview(workflowId, target));
    }

    @PostMapping(value = "/{id}/apply", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<WorkflowIntegration> apply(@PathVariable UUID workflowId, @PathVariable UUID id, @RequestBody JsonNode body) {
        object(body, Set.of("sha256")); String sha256 = text(body, "sha256", 64);
        if (!sha256.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("sha256 must be the exact reviewed lowercase SHA-256");
        return blocking(() -> service.apply(workflowId, id, sha256));
    }

    @PostMapping(value = "/{id}/reconcile", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<WorkflowIntegration> reconcile(@PathVariable UUID workflowId, @PathVariable UUID id, @RequestBody JsonNode body) {
        object(body, Set.of("confirmedStopped", "confirmedTargetReviewed", "notes"));
        boolean stopped = bool(body, "confirmedStopped"), reviewed = bool(body, "confirmedTargetReviewed");
        String notes = text(body, "notes", 4096);
        return blocking(() -> service.reconcile(workflowId, id, stopped, reviewed, notes));
    }

    private static void object(JsonNode body, Set<String> fields) {
        if (body == null || !body.isObject()) throw new IllegalArgumentException("A JSON object is required");
        body.fieldNames().forEachRemaining(field -> { if (!fields.contains(field)) throw new IllegalArgumentException("Unknown integration field: " + field); });
    }
    private static String text(JsonNode body, String field, int max) {
        JsonNode value = body.get(field);
        if (value == null || !value.isTextual() || value.textValue().isBlank() || value.textValue().length() > max) {
            throw new IllegalArgumentException(field + " must be nonblank text with at most " + max + " characters");
        }
        return value.textValue();
    }
    private static UUID uuid(JsonNode body, String field) {
        String value = text(body, field, 36);
        try { UUID id = UUID.fromString(value); if (!id.toString().equalsIgnoreCase(value)) throw new IllegalArgumentException(); return id; }
        catch (IllegalArgumentException invalid) { throw new IllegalArgumentException(field + " must be a canonical UUID"); }
    }
    private static boolean bool(JsonNode body, String field) {
        JsonNode value = body.get(field);
        if (value == null || !value.isBoolean()) throw new IllegalArgumentException(field + " must be a boolean");
        return value.booleanValue();
    }
    private static <T> Mono<T> blocking(Callable<T> work) { return Mono.fromCallable(work).subscribeOn(Schedulers.boundedElastic()); }
}
