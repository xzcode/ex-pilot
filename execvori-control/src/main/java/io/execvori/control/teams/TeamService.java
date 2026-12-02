package io.execvori.control.teams;

import static io.execvori.control.teams.TeamProtocol.*;
import io.execvori.control.access.RemoteAccessProtocol.Role;
import io.execvori.control.access.RemoteAccessStore;
import io.execvori.control.store.ExecutionStore;
import io.execvori.control.store.StoreNotFoundException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Local administrator service. Team changes serialize with M9 actions without entering execution under JDBC locks. */
public final class TeamService {
    private final TeamStore store;
    private final Object gate;
    private final Clock clock;
    public TeamService(ExecutionStore store) { this(store, Clock.systemUTC()); }
    public TeamService(ExecutionStore executionStore, Clock clock) {
        if (!(executionStore instanceof TeamStore teamStore) || !(executionStore instanceof RemoteAccessStore access))
            throw new IllegalArgumentException("The execution store must support team governance and human access");
        this.store = teamStore;
        this.gate = Objects.requireNonNull(access.remoteAccessGate());
        if (gate == executionStore) throw new IllegalArgumentException("The access gate cannot be the JDBC monitor");
        this.clock = Objects.requireNonNull(clock);
    }
    public List<Team> teams(int limit, long offset) { page(limit, offset); return store.listTeams(limit, offset); }
    public Team team(UUID id) { return store.findTeam(Objects.requireNonNull(id)).orElseThrow(() -> new StoreNotFoundException("Team not found")); }
    public Team create(String name, Policy policy) {
        name = TeamProtocol.name(name); Objects.requireNonNull(policy);
        synchronized (gate) { return store.createTeam(UUID.randomUUID(), name, policy, clock.instant()); }
    }
    public Change update(UUID id, long expectedRevision, String name, Status status, Policy policy) {
        revision(expectedRevision); name = TeamProtocol.name(name); Objects.requireNonNull(status); Objects.requireNonNull(policy);
        synchronized (gate) { return store.updateTeam(Objects.requireNonNull(id), expectedRevision, name, status, policy, clock.instant()); }
    }
    public List<ProjectAssignment> projects(UUID teamId) { team(teamId); return store.teamProjects(teamId); }
    public List<WorkerAssignment> workers(UUID teamId) { team(teamId); return store.teamWorkers(teamId); }
    public Change assignProject(UUID teamId, UUID projectId, long expectedRevision) {
        revision(expectedRevision); Objects.requireNonNull(projectId);
        synchronized (gate) { return store.assignTeamProject(Objects.requireNonNull(teamId), projectId, expectedRevision, clock.instant()); }
    }
    public Change assignWorker(UUID teamId, UUID workerId, long expectedRevision) {
        revision(expectedRevision); Objects.requireNonNull(workerId);
        synchronized (gate) { return store.assignTeamWorker(Objects.requireNonNull(teamId), workerId, expectedRevision, clock.instant()); }
    }
    public List<Member> members(UUID teamId, int limit, long offset) { page(limit, offset); team(teamId); return store.listTeamMembers(teamId, limit, offset); }
    public Member member(UUID memberId) { return store.findTeamMember(Objects.requireNonNull(memberId)).orElseThrow(() -> new StoreNotFoundException("Team member not found")); }
    public Member createMember(UUID teamId, long expectedRevision, String name, Role role, List<UUID> projectIds) {
        revision(expectedRevision); name = TeamProtocol.name(name); Objects.requireNonNull(role); projectIds = TeamProtocol.projectIds(projectIds);
        synchronized (gate) { return store.createTeamMember(UUID.randomUUID(), Objects.requireNonNull(teamId), expectedRevision, name, role, projectIds, clock.instant()); }
    }
    public Change revokeMember(UUID teamId, UUID memberId, long expectedRevision) {
        revision(expectedRevision); Objects.requireNonNull(memberId);
        synchronized (gate) { return store.revokeTeamMember(Objects.requireNonNull(teamId), memberId, expectedRevision, clock.instant()); }
    }
    public UsageReport usage(UUID teamId, Instant from, Instant to, int limit, long offset) {
        page(limit, offset); Objects.requireNonNull(from); Objects.requireNonNull(to);
        if (!from.isBefore(to)) throw new IllegalArgumentException("Usage from must precede to (exclusive)");
        return store.teamUsage(Objects.requireNonNull(teamId), from, to, clock.instant(), limit, offset);
    }
    public List<AuditEntry> audit(UUID teamId, int limit, long offset) { page(limit, offset); team(teamId); return store.teamAudit(teamId, limit, offset); }
}
