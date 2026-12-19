package io.execvori.server;

import com.fasterxml.jackson.databind.JsonNode;
import io.execvori.control.access.RemoteAccessProtocol.Role;
import io.execvori.control.access.RemoteAccessService;
import io.execvori.control.store.StoreNotFoundException;
import io.execvori.control.teams.TeamProtocol.Policy;
import io.execvori.control.teams.TeamProtocol.Status;
import io.execvori.control.teams.TeamService;
import java.time.Instant;
import java.time.format.DateTimeParseException;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** Local administrator API. M8 and M9 listeners never proxy these routes. */
@RestController
@RequestMapping(value = "/api/v1/teams", produces = MediaType.APPLICATION_JSON_VALUE)
class TeamController {
    private final TeamService teams;
    private final RemoteAccessService access;

    TeamController(TeamService teams, RemoteAccessService access) {
        this.teams = teams;
        this.access = access;
    }

    @GetMapping
    Mono<Object> teams(@RequestParam(defaultValue = "100") int limit,
                       @RequestParam(defaultValue = "0") long offset) {
        return blocking(() -> teams.teams(limit, offset));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Object> create(@RequestBody JsonNode body) {
        object(body, Set.of("name", "policy"));
        String name = text(body, "name", 120);
        Policy policy = policy(body.get("policy"));
        return blocking(() -> teams.create(name, policy));
    }

    @GetMapping("/{id}")
    Mono<Object> team(@PathVariable UUID id) { return blocking(() -> teams.team(id)); }

    @PostMapping(value = "/{id}/policy", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Object> update(@PathVariable UUID id, @RequestBody JsonNode body) {
        object(body, Set.of("expectedRevision", "name", "status", "policy"));
        long revision = revision(body);
        String name = text(body, "name", 120);
        final Status status;
        try { status = Status.valueOf(text(body, "status", 32)); }
        catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("status must be ACTIVE or SUSPENDED"); }
        Policy policy = policy(body.get("policy"));
        return blocking(() -> teams.update(id, revision, name, status, policy));
    }

    @GetMapping("/{id}/projects")
    Mono<Object> projects(@PathVariable UUID id) { return blocking(() -> teams.projects(id)); }

    @PostMapping(value = "/{id}/projects", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Object> assignProject(@PathVariable UUID id, @RequestBody JsonNode body) {
        object(body, Set.of("projectId", "expectedRevision"));
        UUID project = uuid(body, "projectId");
        long revision = revision(body);
        return blocking(() -> teams.assignProject(id, project, revision));
    }

    @GetMapping("/{id}/workers")
    Mono<Object> workers(@PathVariable UUID id) { return blocking(() -> teams.workers(id)); }

    @PostMapping(value = "/{id}/workers", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Object> assignWorker(@PathVariable UUID id, @RequestBody JsonNode body) {
        object(body, Set.of("workerId", "expectedRevision"));
        UUID worker = uuid(body, "workerId");
        long revision = revision(body);
        return blocking(() -> teams.assignWorker(id, worker, revision));
    }

    @GetMapping("/{id}/members")
    Mono<Object> members(@PathVariable UUID id, @RequestParam(defaultValue = "100") int limit,
                         @RequestParam(defaultValue = "0") long offset) {
        return blocking(() -> teams.members(id, limit, offset));
    }

    @PostMapping(value = "/{id}/members", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Object> addMember(@PathVariable UUID id, @RequestBody JsonNode body) {
        object(body, Set.of("expectedRevision", "name", "role", "projectIds"));
        long revision = revision(body);
        String name = text(body, "name", 120);
        final Role role;
        try { role = Role.valueOf(text(body, "role", 32)); }
        catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("role must be VIEWER or OPERATOR"); }
        List<UUID> projects = new ArrayList<>();
        JsonNode ids = body.get("projectIds");
        if (ids == null || !ids.isArray() || ids.isEmpty() || ids.size() > 100)
            throw new IllegalArgumentException("projectIds must contain 1..100 explicit project IDs");
        for (JsonNode value : ids) projects.add(uuidValue(value, "projectIds"));
        return blocking(() -> teams.createMember(id, revision, name, role, List.copyOf(projects)));
    }

    @PostMapping(value = "/{id}/members/{memberId}/revoke", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Object> revokeMember(@PathVariable UUID id, @PathVariable UUID memberId, @RequestBody JsonNode body) {
        object(body, Set.of("expectedRevision"));
        long revision = revision(body);
        return blocking(() -> teams.revokeMember(id, memberId, revision));
    }

    @PostMapping(value = "/{id}/members/{memberId}/invitations", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<Object> invite(@PathVariable UUID id, @PathVariable UUID memberId, @RequestBody JsonNode body) {
        object(body, Set.of("name", "ttlSeconds", "sessionSeconds", "allowTaskCreation"));
        String name = text(body, "name", 120);
        int ttl = integer(body, "ttlSeconds"), session = integer(body, "sessionSeconds");
        boolean allowTaskCreation = body.has("allowTaskCreation") && RemoteAccessJson.flag(body, "allowTaskCreation");
        return blocking(() -> {
            if (!teams.member(memberId).teamId().equals(id)) throw new StoreNotFoundException("Team member not found");
            return access.createTeamInvitation(memberId, name, ttl, session, allowTaskCreation);
        });
    }

    @GetMapping("/{id}/usage")
    Mono<Object> usage(@PathVariable UUID id, @RequestParam String from, @RequestParam String to,
                       @RequestParam(defaultValue = "100") int limit,
                       @RequestParam(defaultValue = "0") long offset) {
        Instant start = instant(from), end = instant(to);
        return blocking(() -> teams.usage(id, start, end, limit, offset));
    }

    @GetMapping("/{id}/audit")
    Mono<Object> audit(@PathVariable UUID id, @RequestParam(defaultValue = "100") int limit,
                       @RequestParam(defaultValue = "0") long offset) {
        return blocking(() -> teams.audit(id, limit, offset));
    }

    private static Policy policy(JsonNode body) {
        object(body, Set.of("allowedRuntimeIds", "maxActiveRuns", "remoteOperatorAllowed", "maxSessionSeconds"));
        JsonNode ids = body.get("allowedRuntimeIds");
        if (ids == null || !ids.isArray() || ids.size() > 32)
            throw new IllegalArgumentException("allowedRuntimeIds must be an array of implemented runtime identifiers");
        List<String> runtimes = new ArrayList<>();
        for (JsonNode value : ids) {
            if (!value.isTextual()) throw new IllegalArgumentException("allowedRuntimeIds must contain text identifiers");
            runtimes.add(value.textValue());
        }
        JsonNode operator = body.get("remoteOperatorAllowed");
        if (operator == null || !operator.isBoolean()) throw new IllegalArgumentException("remoteOperatorAllowed must be boolean");
        return new Policy(runtimes, integer(body, "maxActiveRuns"), operator.booleanValue(), integer(body, "maxSessionSeconds"));
    }

    private static void object(JsonNode body, Set<String> fields) {
        if (body == null || !body.isObject()) throw new IllegalArgumentException("A JSON object is required");
        body.fieldNames().forEachRemaining(field -> {
            if (!fields.contains(field)) throw new IllegalArgumentException("Unknown request field: " + field);
        });
    }

    private static String text(JsonNode body, String name, int maximum) {
        JsonNode value = body.get(name);
        if (value == null || !value.isTextual() || value.textValue().isBlank() || value.textValue().length() > maximum)
            throw new IllegalArgumentException(name + " must be nonblank text of at most " + maximum + " characters");
        return value.textValue();
    }

    private static int integer(JsonNode body, String name) {
        JsonNode value = body.get(name);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt())
            throw new IllegalArgumentException(name + " must be an integer");
        return value.intValue();
    }

    private static long revision(JsonNode body) {
        JsonNode value = body.get("expectedRevision");
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 1)
            throw new IllegalArgumentException("expectedRevision must be a positive integer");
        return value.longValue();
    }

    private static UUID uuid(JsonNode body, String name) { return uuidValue(body.get(name), name); }

    private static UUID uuidValue(JsonNode value, String name) {
        if (value == null || !value.isTextual()) throw new IllegalArgumentException(name + " must be a UUID");
        try {
            UUID id = UUID.fromString(value.textValue());
            if (!id.toString().equalsIgnoreCase(value.textValue())) throw new IllegalArgumentException();
            return id;
        } catch (IllegalArgumentException invalid) { throw new IllegalArgumentException(name + " must be a full UUID"); }
    }

    private static Instant instant(String value) {
        try { return Instant.parse(value); }
        catch (DateTimeParseException invalid) { throw new IllegalArgumentException("Usage dates require ISO-8601 instants with an offset"); }
    }

    private static Mono<Object> blocking(Callable<?> work) {
        return Mono.fromCallable(() -> (Object) work.call()).subscribeOn(Schedulers.boundedElastic());
    }
}
