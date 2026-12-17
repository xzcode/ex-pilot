package io.execvori.server;

import io.execvori.control.store.TerminalLease;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** Local loopback API only, behind the existing browser origin filter. No remote route registration. */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/terminals")
final class WorkspaceTerminalController {
    private final WorkspaceTerminalService terminals;
    WorkspaceTerminalController(WorkspaceTerminalService terminals) { this.terminals=terminals; }

    @GetMapping("/availability")
    Mono<WorkspaceTerminalService.Availability> availability(@PathVariable UUID projectId) {
        return Mono.just(terminals.availability());
    }
    @GetMapping
    Mono<List<TerminalLease>> list(@PathVariable UUID projectId,@RequestParam(defaultValue="100") int limit,
                                   @RequestParam(defaultValue="0") long offset) {
        return blocking(() -> terminals.list(projectId,limit,offset));
    }
    @GetMapping("/{id}")
    Mono<WorkspaceTerminalService.Status> status(@PathVariable UUID projectId,@PathVariable UUID id) {
        return blocking(() -> terminals.status(projectId,id));
    }
    record Start(String confirmedWorkspace,boolean confirmUnrestrictedShell,int columns,int rows) { }
    @PostMapping("/{id}/start")
    Mono<WorkspaceTerminalService.Status> start(@PathVariable UUID projectId,@PathVariable UUID id,@RequestBody Start body) {
        return blocking(() -> terminals.start(projectId,id,body.confirmedWorkspace(),body.confirmUnrestrictedShell(),
                new WorkspacePty.Size(body.columns(),body.rows())));
    }
    @GetMapping("/{id}/output")
    Mono<WorkspacePty.Snapshot> output(@PathVariable UUID projectId,@PathVariable UUID id,
            @RequestParam(defaultValue="0") long after,@RequestParam(defaultValue="65536") int limit) {
        return blocking(() -> terminals.read(projectId,id,after,limit));
    }
    record Input(String data) { }
    @PostMapping("/{id}/input")
    Mono<WorkspaceTerminalService.Accepted> input(@PathVariable UUID projectId,@PathVariable UUID id,@RequestBody Input body) {
        if (body.data()==null || body.data().length()>21848) throw new IllegalArgumentException("Invalid bounded base64 terminal input");
        byte[] bytes=Base64.getDecoder().decode(body.data());
        return blocking(() -> terminals.input(projectId,id,bytes));
    }
    record Resize(int columns,int rows) { }
    @PostMapping("/{id}/resize")
    Mono<WorkspaceTerminalService.Accepted> resize(@PathVariable UUID projectId,@PathVariable UUID id,@RequestBody Resize body) {
        return blocking(() -> terminals.resize(projectId,id,new WorkspacePty.Size(body.columns(),body.rows())));
    }
    @PostMapping("/{id}/stop")
    Mono<WorkspaceTerminalService.Status> stop(@PathVariable UUID projectId,@PathVariable UUID id) {
        return blocking(() -> terminals.stop(projectId,id));
    }
    record Reconcile(boolean confirmAllProcessesStoppedAndWorkspaceReviewed) { }
    @PostMapping("/{id}/reconcile")
    Mono<WorkspaceTerminalService.Status> reconcile(@PathVariable UUID projectId,@PathVariable UUID id,@RequestBody Reconcile body) {
        return blocking(() -> terminals.reconcile(projectId,id,body.confirmAllProcessesStoppedAndWorkspaceReviewed()));
    }
    private static <T> Mono<T> blocking(Callable<T> call) { return Mono.fromCallable(call).subscribeOn(Schedulers.boundedElastic()); }
}
