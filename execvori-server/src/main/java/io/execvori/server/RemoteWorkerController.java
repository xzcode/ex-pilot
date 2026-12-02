package io.execvori.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;
import io.execvori.control.ExecutionService;
import io.execvori.control.remote.RemoteCoordinator;
import io.execvori.control.remote.RemoteProtocol.Binding;
import io.execvori.control.remote.RemoteProtocol.Enrollment;
import io.execvori.control.remote.RemoteProtocol.Lease;
import io.execvori.control.remote.RemoteProtocol.LeaseState;
import io.execvori.control.remote.RemoteProtocol.Worker;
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

/** Local operator management only. Worker credentials never authorize any of these routes. */
@RestController
@RequestMapping(value = "/api/v1", produces = MediaType.APPLICATION_JSON_VALUE)
public final class RemoteWorkerController {
    private final RemoteCoordinator coordinator;
    private final ExecutionService executions;
    private final RemoteWorkerGateway gateway;

    public RemoteWorkerController(RemoteCoordinator coordinator, ExecutionService executions, RemoteWorkerGateway gateway) {
        this.coordinator = coordinator;
        this.executions = executions;
        this.gateway = gateway;
    }

    @GetMapping("/workers/gateway")
    RemoteWorkerGateway.Status gateway() {
        return gateway.status();
    }

    @GetMapping("/workers")
    Mono<List<Worker>> workers(@RequestParam(defaultValue = "100") int limit,
            @RequestParam(defaultValue = "0") long offset) {
        RemoteWorkerJson.page(limit, offset);
        return blocking(() -> coordinator.workers(limit, offset));
    }

    @GetMapping("/workers/{id}")
    Mono<Worker> worker(@PathVariable UUID id) {
        return blocking(() -> coordinator.worker(id));
    }

    @PostMapping(value = "/workers/enrollments", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Enrollment> enrollment(@RequestBody JsonNode body) {
        RemoteWorkerJson.object(body, Set.of("name", "ttlSeconds"));
        String name = RemoteWorkerJson.text(body, "name", 120);
        int ttl = Math.toIntExact(RemoteWorkerJson.number(body, "ttlSeconds", 30, 3600));
        return blocking(() -> coordinator.createEnrollment(name, ttl));
    }

    @PostMapping(value = "/workers/{id}/revoke", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Worker> revoke(@PathVariable UUID id, @RequestBody JsonNode body) {
        RemoteWorkerJson.object(body, Set.of());
        return blocking(() -> coordinator.revoke(id));
    }

    @GetMapping("/projects/{projectId}/remote-binding")
    Mono<Object> binding(@PathVariable UUID projectId) {
        return blocking(() -> {
            executions.project(projectId);
            Binding value = coordinator.binding(projectId);
            return value == null ? NullNode.getInstance() : value;
        });
    }

    @PostMapping(value = "/projects/{projectId}/remote-binding", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Binding> bind(@PathVariable UUID projectId, @RequestBody JsonNode body) {
        RemoteWorkerJson.object(body, Set.of("workerId", "workspaceId", "runtimeId"));
        UUID workerId = RemoteWorkerJson.uuid(body, "workerId");
        String workspaceId = RemoteWorkerJson.text(body, "workspaceId", 64);
        String runtimeId = RemoteWorkerJson.text(body, "runtimeId", 32);
        return blocking(() -> coordinator.bind(projectId, workerId, workspaceId, runtimeId));
    }

    @GetMapping("/worker-leases")
    Mono<List<Lease>> leases(@RequestParam(required = false) UUID workerId,
            @RequestParam(defaultValue = "100") int limit, @RequestParam(defaultValue = "0") long offset) {
        RemoteWorkerJson.page(limit, offset);
        return blocking(() -> coordinator.leases(workerId, limit, offset));
    }

    @GetMapping("/worker-leases/{id}")
    Mono<Lease> lease(@PathVariable UUID id) {
        return blocking(() -> coordinator.lease(id));
    }

    @PostMapping(value = "/worker-leases/{id}/reconcile", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Lease> reconcile(@PathVariable UUID id, @RequestBody JsonNode body) {
        RemoteWorkerJson.object(body, Set.of("confirmedStopped"));
        boolean confirmed = RemoteWorkerJson.flag(body, "confirmedStopped");
        return blocking(() -> {
            if (!confirmed) throw new IllegalArgumentException("Confirm that the remote runtime and its tools have stopped");
            Lease lease = coordinator.lease(id);
            var guard = executions.executionGuard(lease.projectId());
            if (lease.state() == LeaseState.RECONCILED && (guard == null || !guard.runId().equals(lease.runId()))) {
                // An acknowledgement can be lost after both durable writes. Do not touch a later run's guard.
                return lease;
            }
            // ExecutionService owns both the paused Run and its controller workspace guard.
            // Its remote-specific adapter never resolves a Worker PID with local ProcessHandle.
            executions.reconcileWorkspace(lease.projectId(), lease.runId(), confirmed);
            return coordinator.lease(id);
        });
    }

    private static <T> Mono<T> blocking(Callable<T> operation) {
        return Mono.fromCallable(operation).subscribeOn(Schedulers.boundedElastic());
    }
}
