package io.execvori.server;

import com.fasterxml.jackson.databind.JsonNode;
import io.execvori.control.ExecutionService;
import io.execvori.control.workbench.WorkbenchUsage;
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
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** Local management operations; the authenticated remote human listener exposes none of these routes. */
@RestController
@RequestMapping(value = "/api/v1/workbench", produces = MediaType.APPLICATION_JSON_VALUE)
class WorkbenchExecutionController {
    private final ExecutionService executions;
    WorkbenchExecutionController(ExecutionService executions) { this.executions = executions; }

    @GetMapping("/runs/{id}/follow-up-context")
    Mono<ExecutionService.FollowUpContext> context(@PathVariable UUID id) {
        return blocking(() -> executions.followUpContext(id));
    }

    @PostMapping(value = "/runs/{id}/follow-up", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<ExecutionService.FollowUpResult> followUp(@PathVariable UUID id, @RequestBody JsonNode body,
                                                @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        if (body == null || !body.isObject() || body.size() != 3)
            throw new IllegalArgumentException("A follow-up requires only runtimeId, prompt and contextSha256");
        body.fieldNames().forEachRemaining(field -> {
            if (!Set.of("runtimeId", "prompt", "contextSha256").contains(field) || !body.path(field).isTextual())
                throw new IllegalArgumentException("Follow-up fields must contain text and cannot override execution authority");
        });
        return blocking(() -> executions.followUp(id, body.path("runtimeId").textValue(), body.path("prompt").textValue(),
                body.path("contextSha256").textValue(), key));
    }

    @GetMapping("/runs/{id}/usage")
    Mono<WorkbenchUsage.RunUsage> usage(@PathVariable UUID id) { return blocking(() -> executions.workbenchUsage(id)); }

    @GetMapping("/sessions/{id}/usage")
    Mono<WorkbenchUsage.SessionUsage> sessionUsage(@PathVariable UUID id) {
        return blocking(() -> executions.workbenchSessionUsage(id));
    }

    private static <T> Mono<T> blocking(Callable<T> work) { return Mono.fromCallable(work).subscribeOn(Schedulers.boundedElastic()); }
}
