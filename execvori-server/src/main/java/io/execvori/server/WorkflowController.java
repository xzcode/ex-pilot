package io.execvori.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;
import io.execvori.control.ExecutionService;
import io.execvori.control.WorkflowEvidenceService;
import io.execvori.control.store.StoreNotFoundException;
import io.execvori.control.store.ExecutionStore;
import io.execvori.control.store.WorkflowEvidence;
import io.execvori.domain.Workflow;
import io.execvori.domain.WorkflowNodeInput;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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

/** Local DAG supervision. All run ownership and dependency decisions remain transactional. */
@RestController
@RequestMapping(value = "/api/v1/workflows", produces = MediaType.APPLICATION_JSON_VALUE)
class WorkflowController {
    private final ExecutionService executions;
    private final WorkflowEvidenceService evidence;
    private final ExecutionStore store;

    WorkflowController(ExecutionService executions, WorkflowEvidenceService evidence, ExecutionStore store) {
        this.executions = executions;
        this.evidence = evidence;
        this.store = store;
    }

    @GetMapping
    Mono<List<Workflow>> list(@RequestParam UUID projectId,
            @RequestParam(defaultValue = "100") int limit, @RequestParam(defaultValue = "0") long offset) {
        if (limit < 1 || limit > 1000 || offset < 0) {
            throw new IllegalArgumentException("limit must be between 1 and 1000; offset must be nonnegative");
        }
        return blocking(() -> executions.workflows(projectId, limit, offset));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Workflow> create(@RequestBody JsonNode body,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        object(body, Set.of("projectId", "name", "maxConcurrency", "nodes"));
        UUID projectId = uuid(text(body, "projectId", 36), "projectId");
        String name = text(body, "name", 256);
        JsonNode concurrency = body.get("maxConcurrency");
        if (concurrency == null || !concurrency.isIntegralNumber() || !concurrency.canConvertToInt()
                || concurrency.intValue() < 1 || concurrency.intValue() > 256) {
            throw new IllegalArgumentException("maxConcurrency must be an integer between 1 and 256");
        }
        JsonNode inputNodes = body.get("nodes");
        if (inputNodes == null || !inputNodes.isArray() || inputNodes.isEmpty() || inputNodes.size() > 128) {
            throw new IllegalArgumentException("nodes must be an array with 1..128 tasks");
        }
        List<WorkflowNodeInput> nodes = new ArrayList<>();
        for (JsonNode input : inputNodes) {
            object(input, Set.of("key", "sessionId", "prompt", "scenario", "dependsOn"));
            String key = text(input, "key", 64);
            UUID sessionId = uuid(text(input, "sessionId", 36), "sessionId");
            String prompt = text(input, "prompt", ControlController.MAX_PROMPT_CHARS);
            String scenario = input.has("scenario") ? text(input, "scenario", 32) : "normal";
            List<String> dependencies = new ArrayList<>();
            if (input.has("dependsOn")) {
                JsonNode dependenciesInput = input.get("dependsOn");
                if (!dependenciesInput.isArray() || dependenciesInput.size() > 127) {
                    throw new IllegalArgumentException("dependsOn must be an array of task keys");
                }
                for (JsonNode dependency : dependenciesInput) {
                    if (!dependency.isTextual() || dependency.textValue().isBlank() || dependency.textValue().length() > 64) {
                        throw new IllegalArgumentException("Each dependency must be a bounded task key");
                    }
                    dependencies.add(dependency.textValue());
                }
            }
            nodes.add(new WorkflowNodeInput(key, sessionId, prompt, scenario, dependencies));
        }
        return blocking(() -> executions.createWorkflow(projectId, name, concurrency.intValue(), nodes, idempotencyKey));
    }

    @GetMapping("/{id}")
    Mono<Workflow> show(@PathVariable UUID id) {
        return blocking(() -> executions.workflow(id));
    }

    @PostMapping("/{id}/cancel")
    Mono<Workflow> cancel(@PathVariable UUID id) {
        return blocking(() -> executions.cancelWorkflow(id));
    }

    @GetMapping("/{id}/evidence")
    Mono<Object> evidence(@PathVariable UUID id) {
        return blocking(() -> {
            WorkflowEvidence saved = evidence.evidence(id);
            return saved == null ? NullNode.getInstance() : saved;
        });
    }

    @PostMapping("/{id}/evidence")
    Mono<WorkflowEvidence> capture(@PathVariable UUID id) {
        return blocking(() -> evidence.capture(id));
    }

    @GetMapping("/{id}/evidence/history")
    Mono<List<WorkflowEvidence>> history(@PathVariable UUID id,
            @RequestParam(defaultValue = "100") int limit, @RequestParam(defaultValue = "0") long offset) {
        if (limit < 1 || limit > 1000 || offset < 0) {
            throw new IllegalArgumentException("limit must be between 1 and 1000; offset must be nonnegative");
        }
        return blocking(() -> {
            executions.workflow(id);
            return store.listWorkflowEvidence(id, limit, offset);
        });
    }

    @GetMapping(value = "/{id}/evidence/content", produces = "text/plain;charset=UTF-8")
    Mono<ResponseEntity<String>> content(@PathVariable UUID id) {
        return blocking(() -> {
            WorkflowEvidence saved = evidence.evidence(id);
            if (saved == null) throw new StoreNotFoundException("No workflow evidence has been captured");
            return ResponseEntity.ok().contentType(MediaType.parseMediaType("text/plain;charset=UTF-8"))
                    .header("Cache-Control", "no-store").header("X-Content-Type-Options", "nosniff")
                    .body(saved.content());
        });
    }

    private static void object(JsonNode body, Set<String> allowed) {
        if (body == null || !body.isObject()) throw new IllegalArgumentException("A JSON object is required");
        body.fieldNames().forEachRemaining(key -> {
            if (!allowed.contains(key)) throw new IllegalArgumentException("Unknown workflow field: " + key);
        });
    }

    private static String text(JsonNode body, String key, int max) {
        JsonNode value = body.get(key);
        if (value == null || !value.isTextual() || value.textValue().isBlank() || value.textValue().length() > max) {
            throw new IllegalArgumentException(key + " must be nonblank text with at most " + max + " characters");
        }
        return value.textValue();
    }

    private static UUID uuid(String value, String field) {
        try {
            UUID parsed = UUID.fromString(value);
            if (!parsed.toString().equalsIgnoreCase(value)) throw new IllegalArgumentException();
            return parsed;
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException(field + " must be a canonical UUID");
        }
    }

    private static <T> Mono<T> blocking(Callable<T> operation) {
        return Mono.fromCallable(operation).subscribeOn(Schedulers.boundedElastic());
    }
}
