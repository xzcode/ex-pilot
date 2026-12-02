package io.execvori.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;
import io.execvori.control.engineering.EngineeringProtocol.ReviewDecision;
import io.execvori.control.engineering.EngineeringService;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** Local-only engineering intent, evidence and human acceptance. No credentials or argv in submissions. */
@RestController
@RequestMapping(value = "/api/v1/engineering", produces = MediaType.APPLICATION_JSON_VALUE)
class EngineeringController {
    private final EngineeringService engineering;

    EngineeringController(EngineeringService engineering) { this.engineering = engineering; }

    @GetMapping("/profiles")
    Mono<Object> profiles() { return blocking(engineering::profiles); }

    @GetMapping("/executions")
    Mono<Object> executions(@RequestParam UUID projectId, @RequestParam(defaultValue = "100") int limit,
                            @RequestParam(defaultValue = "0") long offset) {
        page(limit, offset);
        return blocking(() -> engineering.executions(projectId, limit, offset));
    }

    @PostMapping(value = "/executions", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Object> submit(@RequestBody JsonNode body, @RequestHeader(name = "Idempotency-Key") String key) {
        object(body, Set.of("projectId", "profileId", "name", "sourceExecutionId"));
        UUID project = uuid(body, "projectId");
        String profile = text(body, "profileId", 64), name = text(body, "name", 256);
        UUID source = body.hasNonNull("sourceExecutionId") ? uuid(body, "sourceExecutionId") : null;
        return blocking(() -> engineering.submit(project, profile, name, source, key));
    }

    @GetMapping("/executions/{id}")
    Mono<Object> execution(@PathVariable UUID id) { return blocking(() -> engineering.execution(id)); }

    @GetMapping("/executions/{id}/evidence")
    Mono<Object> evidence(@PathVariable UUID id) {
        return blocking(() -> {
            var evidence = engineering.evidence(id);
            return evidence == null ? NullNode.getInstance() : evidence;
        });
    }

    @PostMapping("/executions/{id}/cancel")
    Mono<Object> cancel(@PathVariable UUID id) { return blocking(() -> engineering.cancel(id)); }

    @PostMapping(value = "/executions/{id}/review", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Object> review(@PathVariable UUID id, @RequestBody JsonNode body) {
        object(body, Set.of("decision", "expectedRevision", "evidenceSha256", "notes"));
        final ReviewDecision decision;
        try { decision = ReviewDecision.valueOf(text(body, "decision", 32)); }
        catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("Unknown engineering review decision"); }
        long revision = revision(body);
        String evidence = text(body, "evidenceSha256", 64), notes = text(body, "notes", 4096);
        return blocking(() -> engineering.review(id, decision, revision, evidence, notes));
    }

    @GetMapping("/executions/{id}/reviews")
    Mono<Object> reviews(@PathVariable UUID id, @RequestParam(defaultValue = "100") int limit,
                        @RequestParam(defaultValue = "0") long offset) {
        page(limit, offset);
        return blocking(() -> engineering.reviews(id, limit, offset));
    }

    @PostMapping(value = "/executions/{id}/reconcile", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Object> reconcile(@PathVariable UUID id, @RequestBody JsonNode body) {
        object(body, Set.of("confirmedStopped", "confirmedTargetReviewed", "notes"));
        boolean stopped = bool(body, "confirmedStopped"), target = bool(body, "confirmedTargetReviewed");
        String notes = text(body, "notes", 4096);
        return blocking(() -> engineering.reconcile(id, stopped, target, notes));
    }

    @GetMapping("/executions/{id}/reconciliations")
    Mono<Object> reconciliations(@PathVariable UUID id, @RequestParam(defaultValue = "100") int limit,
                                @RequestParam(defaultValue = "0") long offset) {
        page(limit, offset);
        return blocking(() -> engineering.reconciliations(id, limit, offset));
    }

    @GetMapping("/milestones")
    Mono<Object> milestones(@RequestParam UUID projectId, @RequestParam(defaultValue = "100") int limit,
                           @RequestParam(defaultValue = "0") long offset) {
        page(limit, offset);
        return blocking(() -> engineering.milestones(projectId, limit, offset));
    }

    @PostMapping(value = "/milestones", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Object> milestone(@RequestBody JsonNode body, @RequestHeader(name = "Idempotency-Key") String key) {
        object(body, Set.of("projectId", "name", "description"));
        UUID project = uuid(body, "projectId");
        String name = text(body, "name", 256);
        JsonNode supplied = body.get("description");
        if (supplied != null && (!supplied.isTextual() || supplied.textValue().length() > 4096)) {
            throw new IllegalArgumentException("description must be text with at most 4096 characters");
        }
        String description = supplied == null ? "" : supplied.textValue();
        return blocking(() -> engineering.createMilestone(project, name, description, key));
    }

    @GetMapping("/milestones/{id}")
    Mono<Object> milestone(@PathVariable UUID id) { return blocking(() -> engineering.milestone(id)); }

    @PostMapping(value = "/milestones/{id}/accept", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Object> accept(@PathVariable UUID id, @RequestBody JsonNode body) {
        object(body, Set.of("executionId", "expectedRevision", "notes"));
        UUID execution = uuid(body, "executionId");
        long revision = revision(body);
        String notes = text(body, "notes", 4096);
        return blocking(() -> engineering.acceptMilestone(id, execution, revision, notes));
    }

    @GetMapping("/milestones/{id}/history")
    Mono<Object> milestoneHistory(@PathVariable UUID id, @RequestParam(defaultValue = "100") int limit,
                                 @RequestParam(defaultValue = "0") long offset) {
        page(limit, offset);
        return blocking(() -> engineering.milestoneHistory(id, limit, offset));
    }

    private static void page(int limit, long offset) {
        if (limit < 1 || limit > 1000 || offset < 0) throw new IllegalArgumentException("Invalid pagination bounds");
    }

    private static void object(JsonNode value, Set<String> fields) {
        if (value == null || !value.isObject()) throw new IllegalArgumentException("A JSON object is required");
        value.fieldNames().forEachRemaining(field -> {
            if (!fields.contains(field)) throw new IllegalArgumentException("Unknown engineering field: " + field);
        });
    }

    private static String text(JsonNode value, String field, int max) {
        JsonNode item = value.get(field);
        if (item == null || !item.isTextual() || item.textValue().isBlank() || item.textValue().length() > max) {
            throw new IllegalArgumentException(field + " must be nonblank text with at most " + max + " characters");
        }
        return item.textValue();
    }

    private static UUID uuid(JsonNode value, String field) {
        String input = text(value, field, 36);
        try {
            UUID id = UUID.fromString(input);
            if (!id.toString().equalsIgnoreCase(input)) throw new IllegalArgumentException();
            return id;
        } catch (IllegalArgumentException invalid) { throw new IllegalArgumentException(field + " must be a canonical UUID"); }
    }

    private static boolean bool(JsonNode value, String field) {
        JsonNode item = value.get(field);
        if (item == null || !item.isBoolean()) throw new IllegalArgumentException(field + " must be a boolean");
        return item.booleanValue();
    }

    private static long revision(JsonNode value) {
        JsonNode item = value.get("expectedRevision");
        if (item == null || !item.isIntegralNumber() || !item.canConvertToLong() || item.longValue() < 0) {
            throw new IllegalArgumentException("expectedRevision must be a nonnegative integer");
        }
        return item.longValue();
    }

    private static <T> Mono<T> blocking(Callable<T> work) {
        return Mono.fromCallable(work).subscribeOn(Schedulers.boundedElastic());
    }
}
