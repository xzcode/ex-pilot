package io.execvori.server;

import com.fasterxml.jackson.databind.JsonNode;
import io.execvori.control.ExecutionService;
import io.execvori.control.harness.HarnessMemory;
import static io.execvori.control.harness.HarnessMemory.*;
import java.util.ArrayList;
import java.util.List;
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

/** Local management only. Remote human/Worker listeners do not proxy these routes. */
@RestController
@RequestMapping(value = "/api/v1/harness", produces = MediaType.APPLICATION_JSON_VALUE)
class HarnessController {
    private final ExecutionService executions;
    HarnessController(ExecutionService executions) { this.executions = executions; }

    @GetMapping("/projects/{projectId}/memories")
    Mono<MemoryCatalog> memories(@PathVariable UUID projectId, @RequestParam(defaultValue = "100") int limit,
                                @RequestParam(defaultValue = "0") long offset) {
        return blocking(() -> executions.projectMemories(projectId, limit, offset));
    }
    @PostMapping(value = "/projects/{projectId}/memories", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<MemoryChange> create(@PathVariable UUID projectId, @RequestBody JsonNode body) {
        object(body, Set.of("revision", "title", "content"));
        long revision = revision(body, "revision");
        String title = text(body, "title"), content = text(body, "content");
        return blocking(() -> executions.createProjectMemory(projectId, revision, title, content));
    }
    @PostMapping(value = "/projects/{projectId}/memories/{memoryId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<MemoryChange> edit(@PathVariable UUID projectId, @PathVariable UUID memoryId, @RequestBody JsonNode body) {
        object(body, Set.of("revision", "title", "content"));
        long revision = revision(body, "revision");
        String title = text(body, "title"), content = text(body, "content");
        return blocking(() -> executions.updateProjectMemory(projectId, memoryId, revision, title, content));
    }
    @PostMapping(value = "/projects/{projectId}/memories/{memoryId}/delete", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<MemoryChange> delete(@PathVariable UUID projectId, @PathVariable UUID memoryId, @RequestBody JsonNode body) {
        object(body, Set.of("revision"));
        long revision = revision(body, "revision");
        return blocking(() -> executions.deleteProjectMemory(projectId, memoryId, revision));
    }
    @PostMapping(value = "/sessions/{sessionId}/context-preview", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<ContextReview> preview(@PathVariable UUID sessionId, @RequestBody JsonNode body) {
        object(body, Set.of("prompt", "memoryIds"));
        String prompt = text(body, "prompt"); List<UUID> memories = memoryIds(body);
        return blocking(() -> executions.harnessContextPreview(sessionId, prompt, memories));
    }
    @PostMapping(value = "/sessions/{sessionId}/runs", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<ContextStart> start(@PathVariable UUID sessionId, @RequestBody JsonNode body,
                            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        object(body, Set.of("prompt", "memoryIds", "memoryRevision", "contextSha256"));
        String prompt = text(body, "prompt"), hash = text(body, "contextSha256");
        List<UUID> memories = memoryIds(body); long revision = revision(body, "memoryRevision");
        return blocking(() -> executions.startHarnessRun(sessionId, prompt, memories, revision, hash, key));
    }
    @GetMapping("/runs/{runId}/context")
    Mono<ContextReceipt> context(@PathVariable UUID runId) {
        return blocking(() -> executions.harnessRunContext(runId));
    }
    private static void object(JsonNode value, Set<String> allowed) {
        if (value == null || !value.isObject() || value.size() != allowed.size())
            throw new IllegalArgumentException("Supply exactly the documented fields");
        value.fieldNames().forEachRemaining(field -> {
            if (!allowed.contains(field)) throw new IllegalArgumentException("Unknown field: " + field);
        });
    }
    private static String text(JsonNode body, String name) {
        JsonNode value = body.get(name);
        if (value == null || !value.isTextual()) throw new IllegalArgumentException(name + " must contain text");
        return value.textValue();
    }
    private static long revision(JsonNode body, String name) {
        JsonNode value = body.get(name);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong())
            throw new IllegalArgumentException(name + " must be a nonnegative integer");
        return HarnessMemory.revision(value.longValue());
    }
    private static List<UUID> memoryIds(JsonNode body) {
        JsonNode value = body.get("memoryIds");
        if (value == null || !value.isArray() || value.size() > MAX_SELECTED_MEMORIES)
            throw new IllegalArgumentException("memoryIds must contain at most " + MAX_SELECTED_MEMORIES + " UUIDs");
        List<UUID> ids = new ArrayList<>();
        for (JsonNode id : value) {
            if (!id.isTextual() || !id.textValue().matches("[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{12}"))
                throw new IllegalArgumentException("Every memory ID must be a UUID");
            ids.add(UUID.fromString(id.textValue()));
        }
        return selectedIds(ids);
    }
    private static <T> Mono<T> blocking(Callable<T> work) {
        return Mono.fromCallable(work).subscribeOn(Schedulers.boundedElastic());
    }
}
