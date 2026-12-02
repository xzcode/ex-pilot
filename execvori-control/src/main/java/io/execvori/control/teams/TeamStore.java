package io.execvori.control.teams;

import static io.execvori.control.teams.TeamProtocol.*;
import io.execvori.control.access.RemoteAccessProtocol.InvitationView;
import io.execvori.control.access.RemoteAccessProtocol.Role;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Persistent governance and usage; local services hold the existing human-access gate for mutations. */
public interface TeamStore {
    List<Team> listTeams(int limit, long offset);
    Optional<Team> findTeam(UUID id);
    Team createTeam(UUID id, String name, Policy policy, Instant now);
    Change updateTeam(UUID id, long expectedRevision, String name, Status status, Policy policy, Instant now);
    List<ProjectAssignment> teamProjects(UUID teamId);
    List<WorkerAssignment> teamWorkers(UUID teamId);
    Change assignTeamProject(UUID teamId, UUID projectId, long expectedRevision, Instant now);
    Change assignTeamWorker(UUID teamId, UUID workerId, long expectedRevision, Instant now);
    List<Member> listTeamMembers(UUID teamId, int limit, long offset);
    Optional<Member> findTeamMember(UUID memberId);
    Member createTeamMember(UUID id, UUID teamId, long expectedRevision, String name, Role role,
                            List<UUID> projectIds, Instant now);
    Change revokeTeamMember(UUID teamId, UUID memberId, long expectedRevision, Instant now);
    void createTeamAccessInvitation(UUID memberId, InvitationView invitation, String tokenHash, Instant now);
    UsageReport teamUsage(UUID teamId, Instant from, Instant to, Instant asOf, int limit, long offset);
    List<AuditEntry> teamAudit(UUID teamId, int limit, long offset);
}
