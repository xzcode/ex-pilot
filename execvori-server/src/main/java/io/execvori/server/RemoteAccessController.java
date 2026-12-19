package io.execvori.server;

import com.fasterxml.jackson.databind.JsonNode;
import io.execvori.control.access.RemoteAccessException;
import io.execvori.control.access.RemoteAccessProtocol.AuditEntry;
import io.execvori.control.access.RemoteAccessProtocol.Device;
import io.execvori.control.access.RemoteAccessProtocol.Invitation;
import io.execvori.control.access.RemoteAccessProtocol.InvitationView;
import io.execvori.control.access.RemoteAccessProtocol.Role;
import io.execvori.control.access.RemoteAccessService;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** Only the existing loopback management listener can issue invitations or administer devices. */
@RestController
@RequestMapping(value = "/api/v1/access", produces = MediaType.APPLICATION_JSON_VALUE)
public final class RemoteAccessController {
    private final RemoteAccessService access;
    private final RemoteAccessGateway gateway;

    public RemoteAccessController(RemoteAccessService access, RemoteAccessGateway gateway) {
        this.access = access;
        this.gateway = gateway;
    }

    @GetMapping("/session")
    Map<String, String> session() { return Map.of("mode", "local"); }

    @GetMapping("/gateway")
    RemoteAccessGateway.Status gateway() { return gateway.status(); }

    @GetMapping("/invitations")
    Mono<List<InvitationView>> invitations(@RequestParam(defaultValue = "100") int limit,
            @RequestParam(defaultValue = "0") long offset) {
        return blocking(() -> access.invitations(limit, offset));
    }

    @PostMapping(value = "/invitations", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Invitation> invitation(@RequestBody byte[] bytes) {
        JsonNode body = input(bytes);
        RemoteAccessJson.object(body, Set.of("name", "role", "projectIds", "ttlSeconds", "sessionSeconds", "allowTaskCreation"));
        String name = RemoteAccessJson.text(body, "name", 120);
        Role role = Role.valueOf(RemoteAccessJson.text(body, "role", 20));
        var projects = RemoteAccessJson.projects(body);
        int ttl = Math.toIntExact(RemoteAccessJson.number(body, "ttlSeconds", 30, 3600));
        int session = Math.toIntExact(RemoteAccessJson.number(body, "sessionSeconds", 60, 604800));
        boolean allowTaskCreation = body.has("allowTaskCreation") && RemoteAccessJson.flag(body, "allowTaskCreation");
        return blocking(() -> access.createInvitation(name, role, projects, ttl, session, allowTaskCreation));
    }

    @PostMapping(value = "/invitations/{id}/revoke", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<InvitationView> revokeInvitation(@PathVariable UUID id, @RequestBody byte[] body) {
        RemoteAccessJson.object(input(body), Set.of());
        return blocking(() -> access.revokeInvitation(id));
    }

    @GetMapping("/devices")
    Mono<List<Device>> devices(@RequestParam(defaultValue = "100") int limit,
            @RequestParam(defaultValue = "0") long offset) {
        return blocking(() -> access.devices(limit, offset));
    }

    @PostMapping(value = "/devices/{id}/revoke", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Device> revokeDevice(@PathVariable UUID id, @RequestBody byte[] body) {
        RemoteAccessJson.object(input(body), Set.of());
        return blocking(() -> access.revokeDevice(id));
    }

    @GetMapping("/audit")
    Mono<List<AuditEntry>> audit(@RequestParam(defaultValue = "100") int limit,
            @RequestParam(defaultValue = "0") long offset) {
        return blocking(() -> access.audit(limit, offset));
    }

    @ExceptionHandler(RemoteAccessException.class)
    ResponseEntity<ApiError> accessError(RemoteAccessException error) {
        return ResponseEntity.status(error.status()).contentType(MediaType.APPLICATION_JSON)
                .body(new ApiError(error.code(), error.getMessage()));
    }

    private static JsonNode input(byte[] bytes) {
        if (bytes != null && bytes.length > RemoteAccessJson.BODY_LIMIT) {
            throw new RemoteAccessException(413, "REQUEST_TOO_LARGE", "The request body exceeds its 16 KiB limit");
        }
        return RemoteAccessJson.read(bytes);
    }

    private static <T> Mono<T> blocking(Callable<T> work) {
        return Mono.fromCallable(work).subscribeOn(Schedulers.boundedElastic());
    }
}
