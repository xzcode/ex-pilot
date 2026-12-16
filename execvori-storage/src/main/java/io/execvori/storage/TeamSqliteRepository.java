package io.execvori.storage;

import static io.execvori.control.teams.TeamProtocol.*;
import io.execvori.control.access.RemoteAccessProtocol.Device;
import io.execvori.control.access.RemoteAccessProtocol.InvitationView;
import io.execvori.control.access.RemoteAccessProtocol.Role;
import io.execvori.control.access.RemoteAccessService;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreNotFoundException;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.runtime.spi.EventPayload;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** All calls use the owning store monitor and its transaction. Never calls execution or access services. */
final class TeamSqliteRepository {
    private static final DateTimeFormatter TIME = new DateTimeFormatterBuilder().appendInstant(9).toFormatter();
    private static final String LEASE_OWNED = "(l.state IN ('OFFERED','ACTIVE','CANCELING','UNCERTAIN') OR (l.state='FINISHED' AND l.processed_sequence<l.last_sequence))";
    /** The same predicate is used before LIMIT and again in the atomic run claim. */
    static final String RUN_ELIGIBLE = """
        AND (NOT EXISTS (SELECT 1 FROM team_projects tp JOIN sessions ts ON ts.project_id=tp.project_id WHERE ts.id=r.session_id)
          OR EXISTS (SELECT 1 FROM sessions ts JOIN team_projects tp ON tp.project_id=ts.project_id
              JOIN teams t ON t.id=tp.team_id WHERE ts.id=r.session_id AND t.status='ACTIVE'
              AND EXISTS (SELECT 1 FROM team_runtimes tr WHERE tr.team_id=t.id AND tr.runtime_id=ts.runtime_id)
              AND (t.max_active_runs=0 OR (SELECT COUNT(*) FROM runs ar JOIN sessions axs ON axs.id=ar.session_id
                  JOIN team_projects atp ON atp.project_id=axs.project_id WHERE atp.team_id=t.id AND ar.id<>r.id AND
                  (ar.state IN ('RUNNING','WAITING_APPROVAL','RECOVERING')
                    OR EXISTS(SELECT 1 FROM workspace_execution_guards g WHERE g.run_id=ar.id)
                    OR EXISTS(SELECT 1 FROM remote_leases l WHERE l.run_id=ar.id AND
                      (l.state IN ('OFFERED','ACTIVE','CANCELING','UNCERTAIN') OR (l.state='FINISHED' AND l.processed_sequence<l.last_sequence))))) < t.max_active_runs)))
        AND NOT EXISTS (SELECT 1 FROM sessions ts JOIN remote_bindings b ON b.project_id=ts.project_id
          LEFT JOIN team_projects tp ON tp.project_id=ts.project_id LEFT JOIN team_workers tw ON tw.worker_id=b.worker_id
          WHERE ts.id=r.session_id AND ts.runtime_id='remote' AND
          ((tp.team_id IS NULL AND tw.team_id IS NOT NULL) OR (tp.team_id IS NOT NULL AND
            (tw.team_id IS NULL OR tw.team_id<>tp.team_id OR NOT EXISTS
              (SELECT 1 FROM team_runtimes br WHERE br.team_id=tp.team_id AND br.runtime_id=b.runtime_id)))))
        """;
    private final Connection db;
    TeamSqliteRepository(Connection db) { this.db = db; }

    List<Team> teams(int limit, long offset) throws SQLException { page(limit, offset); return rows("SELECT * FROM teams ORDER BY rowid DESC LIMIT ? OFFSET ?", this::team, limit, offset); }
    Optional<Team> findTeam(UUID id) throws SQLException { return one("SELECT * FROM teams WHERE id=?", this::team, id); }
    Team requiredTeam(UUID id) throws SQLException { return findTeam(id).orElseThrow(() -> new StoreNotFoundException("Team not found")); }
    Team create(UUID id, String name, Policy policy, Instant now) throws SQLException {
        name = io.execvori.control.teams.TeamProtocol.name(name); Objects.requireNonNull(policy);
        update("INSERT INTO teams(id,name,revision,status,max_active_runs,remote_operator_allowed,max_session_seconds,created_at,updated_at) VALUES(?,?,1,'ACTIVE',?,?,?,?,?)",
                id, name, policy.maxActiveRuns(), policy.remoteOperatorAllowed()?1:0, policy.maxSessionSeconds(), now, now);
        runtimes(id, policy);
        audit(id, "TEAM_CREATED", id, 1, Counts.ZERO, now);
        return requiredTeam(id);
    }
    Change updateTeam(UUID id, long expected, String name, Status status, Policy policy, Instant now) throws SQLException {
        Team old = revision(id, expected); name = io.execvori.control.teams.TeamProtocol.name(name);
        Objects.requireNonNull(status); Objects.requireNonNull(policy);
        boolean tightening = !policy.allowedRuntimeIds().containsAll(old.policy().allowedRuntimeIds())
                || (policy.maxActiveRuns()>0 && (old.policy().maxActiveRuns()==0 || policy.maxActiveRuns()<old.policy().maxActiveRuns()))
                || (!policy.remoteOperatorAllowed() && old.policy().remoteOperatorAllowed())
                || policy.maxSessionSeconds()<old.policy().maxSessionSeconds();
        Counts revoked = (status==Status.SUSPENDED || tightening) ? revokeTeamAccess(id, now) : Counts.ZERO;
        update("UPDATE teams SET name=?,status=?,revision=revision+1,max_active_runs=?,remote_operator_allowed=?,max_session_seconds=?,updated_at=? WHERE id=?",
                name, status, policy.maxActiveRuns(), policy.remoteOperatorAllowed()?1:0, policy.maxSessionSeconds(), now, id);
        update("DELETE FROM team_runtimes WHERE team_id=?", id); runtimes(id, policy);
        audit(id, status!=old.status()?"TEAM_STATUS_CHANGED":"TEAM_POLICY_UPDATED", id, expected+1, revoked, now);
        return new Change(requiredTeam(id), revoked.invitations(), revoked.devices());
    }
    List<ProjectAssignment> projects(UUID teamId) throws SQLException {
        requiredTeam(teamId);
        return rows("SELECT * FROM team_projects WHERE team_id=? ORDER BY created_at,project_id", r -> new ProjectAssignment(uuid(r,"team_id"), uuid(r,"project_id"), instant(r,"created_at")), teamId);
    }
    List<WorkerAssignment> workers(UUID teamId) throws SQLException {
        requiredTeam(teamId);
        return rows("SELECT * FROM team_workers WHERE team_id=? ORDER BY created_at,worker_id", r -> new WorkerAssignment(uuid(r,"team_id"), uuid(r,"worker_id"), instant(r,"created_at")), teamId);
    }
    Change assignProject(UUID teamId, UUID projectId, long expected, Instant now) throws SQLException {
        Team team = revision(teamId, expected); active(team);
        if (count("SELECT COUNT(*) FROM projects WHERE id=?",projectId)!=1) throw new StoreNotFoundException("Project not found");
        if (projectTeam(projectId).isPresent()) throw new StoreConflictException("Project ownership is permanent; it is already assigned to a team");
        Optional<UUID> parent = one("SELECT parent_project_id FROM managed_worktrees WHERE project_id=?", r -> uuid(r,"parent_project_id"), projectId);
        if (parent.isPresent()) throw new StoreConflictException("Managed worktree projects inherit their parent's team; assign the parent project");
        List<UUID> descendants = rows("WITH RECURSIVE tree(id) AS (SELECT ? UNION SELECT w.project_id FROM managed_worktrees w JOIN tree ON w.parent_project_id=tree.id) SELECT id FROM tree", r -> uuid(r,"id"), projectId);
        for (UUID project : descendants) {
            if (projectTeam(project).isPresent()) throw new StoreConflictException("A child project already has a team owner");
            requireIdleProject(project);
            Optional<UUID> boundWorker = one("SELECT worker_id FROM remote_bindings WHERE project_id=?", r -> uuid(r,"worker_id"),project);
            if (boundWorker.isPresent() && !workerTeam(boundWorker.get()).filter(teamId::equals).isPresent())
                throw new StoreConflictException("Assign the existing bound Worker to this same team before adopting the project");
        }
        Counts revoked = Counts.ZERO;
        for (UUID project : descendants) {
            revoked = revoked.plus(revokeProjectAccess(project, now));
            update("INSERT INTO team_projects(project_id,team_id,created_at) VALUES(?,?,?)",project,teamId,now);
        }
        bump(teamId, now); audit(teamId,"PROJECT_ASSIGNED",projectId,expected+1,revoked,now);
        return new Change(requiredTeam(teamId),revoked.invitations(),revoked.devices());
    }
    Change assignWorker(UUID teamId, UUID workerId, long expected, Instant now) throws SQLException {
        Team team = revision(teamId,expected); active(team);
        if (count("SELECT COUNT(*) FROM remote_workers WHERE id=? AND revoked_at IS NULL",workerId)!=1) throw new StoreNotFoundException("Active Worker not found");
        if (workerTeam(workerId).isPresent()) throw new StoreConflictException("Worker ownership is permanent; it is already assigned to a team");
        if (count("SELECT COUNT(*) FROM remote_leases l WHERE l.worker_id=? AND "+LEASE_OWNED,workerId)!=0)
            throw new StoreConflictException("Worker has an active or unresolved lease");
        for (UUID project : rows("SELECT project_id FROM remote_bindings WHERE worker_id=?",r -> uuid(r,"project_id"),workerId)) {
            requireIdleProject(project);
            if (projectTeam(project).filter(owner -> !owner.equals(teamId)).isPresent()) throw new StoreConflictException("Worker is bound to another team's project");
        }
        update("INSERT INTO team_workers(worker_id,team_id,created_at) VALUES(?,?,?)",workerId,teamId,now);
        bump(teamId,now); audit(teamId,"WORKER_ASSIGNED",workerId,expected+1,Counts.ZERO,now);
        return new Change(requiredTeam(teamId),0,0);
    }
    void inheritProject(UUID parentId, UUID childId, Instant now) throws SQLException {
        Optional<UUID> owner=projectTeam(parentId); if(owner.isEmpty()) return;
        Team team=requiredTeam(owner.get()); active(team);
        update("INSERT INTO team_projects(project_id,team_id,created_at) VALUES(?,?,?)",childId,owner.get(),now);
        bump(owner.get(),now); audit(owner.get(),"WORKTREE_INHERITED",childId,team.revision()+1,Counts.ZERO,now);
    }

    List<Member> members(UUID teamId,int limit,long offset) throws SQLException { page(limit,offset); requiredTeam(teamId); return rows("SELECT * FROM team_members WHERE team_id=? ORDER BY rowid DESC LIMIT ? OFFSET ?",this::member,teamId,limit,offset); }
    Optional<Member> findMember(UUID memberId) throws SQLException { return one("SELECT * FROM team_members WHERE id=?",this::member,memberId); }
    Member requiredMember(UUID memberId) throws SQLException { return findMember(memberId).orElseThrow(() -> new StoreNotFoundException("Team member not found")); }
    Member createMember(UUID id,UUID teamId,long expected,String name,Role role,List<UUID> projectIds,Instant now) throws SQLException {
        Team team=revision(teamId,expected); active(team); Objects.requireNonNull(role);
        name=io.execvori.control.teams.TeamProtocol.name(name); projectIds=io.execvori.control.teams.TeamProtocol.projectIds(projectIds);
        for(UUID project:projectIds) if(!projectTeam(project).filter(teamId::equals).isPresent()) throw new StoreConflictException("Every member project must belong to the selected team");
        update("INSERT INTO team_members(id,team_id,name,role,created_at) VALUES(?,?,?,?,?)",id,teamId,name,role,now);
        int ordinal=0; for(UUID project:projectIds) update("INSERT INTO team_member_projects(member_id,project_id,ordinal) VALUES(?,?,?)",id,project,ordinal++);
        bump(teamId,now); audit(teamId,"MEMBER_CREATED",id,expected+1,Counts.ZERO,now); return requiredMember(id);
    }
    Change revokeMember(UUID teamId,UUID memberId,long expected,Instant now) throws SQLException {
        revision(teamId,expected); Member member=requiredMember(memberId);
        if(!member.teamId().equals(teamId)) throw new StoreNotFoundException("Team member not found");
        if(member.revokedAt()!=null) throw new StoreConflictException("Member is already revoked");
        Counts revoked=revokeInvitations("SELECT invitation_id FROM team_invitations WHERE member_id=?",now,memberId);
        update("UPDATE team_members SET revoked_at=? WHERE id=?",now,memberId);
        bump(teamId,now); audit(teamId,"MEMBER_REVOKED",memberId,expected+1,revoked,now);
        return new Change(requiredTeam(teamId),revoked.invitations(),revoked.devices());
    }
    void requireLegacyInvitation(InvitationView invitation) throws SQLException {
        for(UUID project:invitation.projectIds()) if(projectTeam(project).isPresent())
            throw new StoreConflictException("Managed projects require a team-member invitation");
    }
    void requireTeamInvitation(UUID memberId,InvitationView invitation) throws SQLException {
        Member member=requiredMember(memberId); Team team=requiredTeam(member.teamId()); active(team);
        if(member.revokedAt()!=null || invitation.role()!=member.role() || !invitation.projectIds().equals(member.projectIds()))
            throw new StoreConflictException("Invitation must retain its active member's explicit role and project scope");
        if(invitation.sessionSeconds()>team.policy().maxSessionSeconds()
                || (invitation.role()==Role.OPERATOR && !team.policy().remoteOperatorAllowed()))
            throw new StoreConflictException("Team policy does not permit the requested device role or session lifetime");
        for(UUID project:invitation.projectIds()) if(!projectTeam(project).filter(member.teamId()::equals).isPresent())
            throw new StoreConflictException("Invitation project ownership changed");
    }
    void linkInvitation(UUID memberId,InvitationView invitation,Instant now) throws SQLException {
        update("INSERT INTO team_invitations(invitation_id,member_id) VALUES(?,?)",invitation.id(),memberId);
        Member member=requiredMember(memberId); Team team=requiredTeam(member.teamId());
        audit(team.id(),"MEMBER_INVITATION_CREATED",invitation.id(),team.revision(),Counts.ZERO,now);
    }
    void requirePairing(InvitationView invitation) throws SQLException {
        Optional<UUID> member=one("SELECT member_id FROM team_invitations WHERE invitation_id=?",r -> uuid(r,"member_id"),invitation.id());
        try { if(member.isPresent()) requireTeamInvitation(member.get(),invitation); else requireLegacyInvitation(invitation); }
        catch(StoreConflictException|StoreNotFoundException invalid) { throw RemoteAccessService.pairingUnavailable(); }
    }
    Optional<Device> effectiveDevice(Device original,Instant now) throws SQLException {
        Optional<UUID> memberId=one("SELECT ti.member_id FROM access_devices d JOIN team_invitations ti ON ti.invitation_id=d.invitation_id WHERE d.id=?",r -> uuid(r,"member_id"),original.id());
        if(memberId.isEmpty()) {
            for(UUID project:original.projectIds()) if(projectTeam(project).isPresent()) return Optional.empty();
            return Optional.of(original);
        }
        Member member=requiredMember(memberId.get()); Team team=requiredTeam(member.teamId());
        if(member.revokedAt()!=null || team.status()!=Status.ACTIVE) return Optional.empty();
        List<UUID> projects=new ArrayList<>();
        for(UUID project:original.projectIds()) if(member.projectIds().contains(project) && projectTeam(project).filter(member.teamId()::equals).isPresent()) projects.add(project);
        Instant policyExpiry=original.createdAt().plusSeconds(team.policy().maxSessionSeconds());
        Instant expiry=original.expiresAt().isBefore(policyExpiry)?original.expiresAt():policyExpiry;
        if(projects.isEmpty() || !expiry.isAfter(now)) return Optional.empty();
        Role role=original.role()==Role.OPERATOR && member.role()==Role.OPERATOR && team.policy().remoteOperatorAllowed()?Role.OPERATOR:Role.VIEWER;
        return Optional.of(new Device(original.id(),original.name(),role,projects,original.createdAt(),expiry,original.revokedAt(),original.lastSeenAt()));
    }

    void requireRemoteBinding(UUID project,UUID worker,String runtime) throws SQLException {
        Optional<UUID> projectTeam=projectTeam(project),workerTeam=workerTeam(worker);
        if(projectTeam.isEmpty() && workerTeam.isEmpty()) return;
        if(projectTeam.isEmpty() || workerTeam.isEmpty() || !projectTeam.equals(workerTeam))
            throw new StoreConflictException("Managed remote execution requires project and Worker to belong to the same team");
        Team team=requiredTeam(projectTeam.get()); active(team);
        if(!team.policy().allowedRuntimeIds().contains("remote") || !team.policy().allowedRuntimeIds().contains(runtime))
            throw new StoreConflictException("Team policy rejects the controller or bound Worker runtime");
    }
    void admit(ManagedRun managed,Session session) throws SQLException {
        Optional<UUID> owner=projectTeam(session.projectId());
        if(owner.isPresent()) {
            Team team=requiredTeam(owner.get()); active(team);
            if(!team.policy().allowedRuntimeIds().contains(session.runtimeId())) throw new StoreConflictException("Team policy rejects this runtime");
        }
        if("remote".equals(session.runtimeId())) {
            Optional<RemoteBinding> binding=one("SELECT worker_id,runtime_id FROM remote_bindings WHERE project_id=?",r -> new RemoteBinding(uuid(r,"worker_id"),r.getString("runtime_id")),session.projectId());
            if(binding.isPresent()) requireRemoteBinding(session.projectId(),binding.get().worker(),binding.get().runtime());
            else if(owner.isPresent()) throw new StoreConflictException("Managed remote execution requires an explicit same-team Worker binding");
        }
    }
    void recordAdmission(ManagedRun managed,Session session) throws SQLException {
        Optional<UUID> owner=projectTeam(session.projectId()); if(owner.isEmpty()) return;
        Team team=requiredTeam(owner.get());
        update("INSERT INTO team_run_usage(run_id,team_id,project_id,runtime_id,policy_revision,created_at) VALUES(?,?,?,?,?,?)",
                managed.run().id(),team.id(),session.projectId(),session.runtimeId(),team.revision(),managed.run().createdAt());
    }
    void requireClaim(UUID runId) throws SQLException {
        if(count("SELECT COUNT(*) FROM runs r WHERE r.id=? AND r.state='QUEUED' "+RUN_ELIGIBLE,runId)!=1)
            throw new StoreConflictException("Team policy or active-run allowance changed before dispatch");
    }
    void recordUsage(UUID runId,UUID eventId,EventPayload payload,Instant now) throws SQLException {
        if(!(payload instanceof EventPayload.ModelUsage usage) || count("SELECT COUNT(*) FROM team_run_usage WHERE run_id=?",runId)==0) return;
        update("INSERT INTO team_usage_events(event_id,run_id,prompt_tokens,completion_tokens,total_tokens,created_at) VALUES(?,?,?,?,?,?)",
                eventId,runId,usage.promptTokens(),usage.completionTokens(),usage.totalTokens(),now);
    }
    UsageReport usage(UUID teamId,Instant from,Instant to,Instant asOf,int limit,long offset) throws SQLException {
        requiredTeam(teamId); page(limit,offset); if(!from.isBefore(to)) throw new IllegalArgumentException("Usage interval must be [from,to)");
        Instant observed=Instant.now(); if(observed.isAfter(asOf)) asOf=observed;
        String cohort=" FROM team_run_usage u JOIN runs r ON r.id=u.run_id LEFT JOIN (SELECT run_id,COUNT(*) AS usage_count,SUM(prompt_tokens) AS prompt_tokens,SUM(completion_tokens) AS completion_tokens,SUM(total_tokens) AS total_tokens FROM team_usage_events GROUP BY run_id) e ON e.run_id=u.run_id WHERE u.team_id=? AND u.created_at>=? AND u.created_at<? ";
        Totals totals=one("SELECT COUNT(*) AS run_count,COALESCE(SUM(CASE WHEN e.usage_count>0 THEN 1 ELSE 0 END),0) AS reported_count,SUM(e.prompt_tokens) AS prompt_tokens,SUM(e.completion_tokens) AS completion_tokens,SUM(e.total_tokens) AS total_tokens"+cohort,
                r -> new Totals(r.getLong("run_count"),r.getLong("reported_count"),nullableLong(r,"prompt_tokens"),nullableLong(r,"completion_tokens"),nullableLong(r,"total_tokens")),teamId,from,to).orElseThrow();
        List<UsageRow> pageRows=rows("SELECT u.*,r.state,r.updated_at,COALESCE(e.usage_count,0) AS usage_count,e.prompt_tokens,e.completion_tokens,e.total_tokens"+cohort+" ORDER BY u.created_at,u.run_id LIMIT ? OFFSET ?",
                r -> new UsageRow(uuid(r,"run_id"),uuid(r,"project_id"),r.getString("runtime_id"),r.getLong("policy_revision"),RunState.valueOf(r.getString("state")),instant(r,"created_at"),instant(r,"updated_at"),r.getLong("usage_count")==0?UsageStatus.NOT_REPORTED:UsageStatus.REPORTED,r.getLong("usage_count"),nullableLong(r,"prompt_tokens"),nullableLong(r,"completion_tokens"),nullableLong(r,"total_tokens")),teamId,from,to,limit,offset);
        UsageStatus status=totals.reported()==0?UsageStatus.NOT_REPORTED:totals.reported()==totals.runs()?UsageStatus.REPORTED:UsageStatus.PARTIAL;
        return new UsageReport(teamId,from,to,asOf,totals.runs(),totals.reported(),totals.runs()-totals.reported(),status,totals.prompt(),totals.completion(),totals.total(),pageRows,limit,offset);
    }
    List<AuditEntry> audits(UUID teamId,int limit,long offset) throws SQLException {
        requiredTeam(teamId); page(limit,offset);
        return rows("SELECT * FROM team_audit WHERE team_id=? ORDER BY sequence DESC LIMIT ? OFFSET ?",r -> new AuditEntry(r.getLong("sequence"),uuid(r,"id"),uuid(r,"team_id"),r.getString("action"),uuid(r,"resource_id"),r.getLong("revision"),r.getInt("revoked_invitations"),r.getInt("revoked_devices"),instant(r,"created_at")),teamId,limit,offset);
    }

    private Optional<UUID> projectTeam(UUID project) throws SQLException { return one("SELECT team_id FROM team_projects WHERE project_id=?",r -> uuid(r,"team_id"),project); }
    private Optional<UUID> workerTeam(UUID worker) throws SQLException { return one("SELECT team_id FROM team_workers WHERE worker_id=?",r -> uuid(r,"team_id"),worker); }
    private void requireIdleProject(UUID project) throws SQLException {
        java.nio.file.Path root = one("SELECT COALESCE(a.workspace,p.workspace) FROM projects p LEFT JOIN workspace_authorizations a ON a.project_id=p.id WHERE p.id=?",
                r -> java.nio.file.Path.of(r.getString(1)), project).orElseThrow(() -> new StoreNotFoundException("Project not found"));
        for (var reserved : rows("SELECT workspace FROM terminal_leases WHERE state<>'RELEASED'",
                r -> java.nio.file.Path.of(r.getString(1)))) {
            if (SqliteExecutionStore.pathsOverlap(root, reserved))
                throw new StoreConflictException("Close or reconcile the overlapping terminal before team adoption");
        }
        if(count("SELECT COUNT(*) FROM runs r JOIN sessions s ON s.id=r.session_id WHERE s.project_id=? AND r.state NOT IN ('SUCCEEDED','FAILED','CANCELED')",project)!=0
                || count("SELECT COUNT(*) FROM workspace_execution_guards WHERE project_id=?",project)!=0
                || count("SELECT COUNT(*) FROM workflow_integrations WHERE target_project_id=? AND state IN ('APPLYING','RECOVERY_REQUIRED')",project)!=0
                || count("SELECT COUNT(*) FROM remote_leases l WHERE l.project_id=? AND "+LEASE_OWNED,project)!=0
                || count("SELECT COUNT(*) FROM managed_worktrees WHERE project_id=? AND state NOT IN ('READY','REMOVED')",project)!=0)
            throw new StoreConflictException("Project has queued, active or unresolved work; reconcile it before team adoption");
    }
    private Team revision(UUID teamId,long expected) throws SQLException {
        io.execvori.control.teams.TeamProtocol.revision(expected); Team team=requiredTeam(teamId);
        if(team.revision()!=expected) throw new StoreConflictException("Team revision changed; reload before updating"); return team;
    }
    private static void active(Team team) { if(team.status()!=Status.ACTIVE) throw new StoreConflictException("Team is suspended"); }
    private void bump(UUID teamId,Instant now) throws SQLException { update("UPDATE teams SET revision=revision+1,updated_at=? WHERE id=?",now,teamId); }
    private void runtimes(UUID id,Policy policy) throws SQLException {
        int ordinal=0; for(String runtime:policy.allowedRuntimeIds()) update("INSERT INTO team_runtimes(team_id,runtime_id,ordinal) VALUES(?,?,?)",id,runtime,ordinal++);
    }
    private Counts revokeTeamAccess(UUID id,Instant now) throws SQLException {
        return revokeInvitations("SELECT ti.invitation_id FROM team_invitations ti JOIN team_members m ON m.id=ti.member_id WHERE m.team_id=?",now,id);
    }
    private Counts revokeProjectAccess(UUID project,Instant now) throws SQLException {
        return revokeInvitations("SELECT invitation_id FROM access_invitation_projects WHERE project_id=?",now,project);
    }
    private Counts revokeInvitations(String select,Instant now,Object...args) throws SQLException {
        int invitations=0,devices=0;
        for(UUID id:rows(select,r -> UUID.fromString(r.getString(1)),args)) {
            int changed=update("UPDATE access_invitations SET revoked_at=? WHERE id=? AND revoked_at IS NULL",now,id);
            if(changed!=0) { invitations+=changed; accessAudit("INVITATION_REVOKED",null,id,now); }
            for(UUID device:rows("SELECT id FROM access_devices WHERE invitation_id=? AND revoked_at IS NULL",r -> uuid(r,"id"),id)) {
                devices+=update("UPDATE access_devices SET revoked_at=? WHERE id=? AND revoked_at IS NULL",now,device);
                accessAudit("DEVICE_REVOKED",null,device,now);
            }
        }
        return new Counts(invitations,devices);
    }
    private void accessAudit(String action,UUID actor,UUID resource,Instant now) throws SQLException {
        update("INSERT INTO access_audit(id,device_id,action,resource_id,outcome,created_at,completed_at) VALUES(?,?,?,?,'SUCCEEDED',?,?)",UUID.randomUUID(),actor,action,resource,now,now);
    }
    private void audit(UUID teamId,String action,UUID resource,long revision,Counts counts,Instant now) throws SQLException {
        update("INSERT INTO team_audit(id,team_id,action,resource_id,revision,revoked_invitations,revoked_devices,created_at) VALUES(?,?,?,?,?,?,?,?)",UUID.randomUUID(),teamId,action,resource,revision,counts.invitations(),counts.devices(),now);
    }
    private Team team(ResultSet row) throws SQLException {
        UUID id=uuid(row,"id"); List<String> runtimes=rows("SELECT runtime_id FROM team_runtimes WHERE team_id=? ORDER BY ordinal",r -> r.getString(1),id);
        return new Team(id,row.getString("name"),row.getLong("revision"),Status.valueOf(row.getString("status")),new Policy(runtimes,row.getInt("max_active_runs"),row.getInt("remote_operator_allowed")==1,row.getInt("max_session_seconds")),instant(row,"created_at"),instant(row,"updated_at"));
    }
    private Member member(ResultSet row) throws SQLException {
        UUID id=uuid(row,"id"); List<UUID> projects=rows("SELECT project_id FROM team_member_projects WHERE member_id=? ORDER BY ordinal",r -> uuid(r,"project_id"),id);
        return new Member(id,uuid(row,"team_id"),row.getString("name"),Role.valueOf(row.getString("role")),projects,instant(row,"created_at"),instant(row,"revoked_at"));
    }
    private static UUID uuid(ResultSet r,String column) throws SQLException { String s=r.getString(column); return s==null?null:UUID.fromString(s); }
    private static Instant instant(ResultSet r,String column) throws SQLException { String s=r.getString(column); return s==null?null:Instant.parse(s); }
    private static Long nullableLong(ResultSet r,String column) throws SQLException { long n=r.getLong(column); return r.wasNull()?null:n; }
    private long count(String sql,Object...values) throws SQLException { return one(sql,r -> r.getLong(1),values).orElse(0L); }
    private int update(String sql,Object...values) throws SQLException { try(PreparedStatement s=db.prepareStatement(sql)) { bind(s,values); return s.executeUpdate(); } }
    private <T> Optional<T> one(String sql,Row<T> mapper,Object...values) throws SQLException { List<T> found=rows(sql,mapper,values); return found.isEmpty()?Optional.empty():Optional.of(found.getFirst()); }
    private <T> List<T> rows(String sql,Row<T> mapper,Object...values) throws SQLException {
        try(PreparedStatement s=db.prepareStatement(sql)) { bind(s,values); try(ResultSet r=s.executeQuery()) { List<T> result=new ArrayList<>(); while(r.next()) result.add(mapper.read(r)); return List.copyOf(result); } }
    }
    private static void bind(PreparedStatement s,Object...values) throws SQLException {
        for(int i=0;i<values.length;i++) { Object value=values[i]; if(value instanceof Instant t) value=TIME.format(t); else if(value instanceof UUID || value instanceof Enum<?>) value=value.toString(); s.setObject(i+1,value); }
    }
    private record Counts(int invitations,int devices) {
        private static final Counts ZERO=new Counts(0,0);
        Counts plus(Counts other) { return new Counts(Math.addExact(invitations,other.invitations),Math.addExact(devices,other.devices)); }
    }
    private record Totals(long runs,long reported,Long prompt,Long completion,Long total) { }
    private record RemoteBinding(UUID worker,String runtime) { }
    @FunctionalInterface private interface Row<T> { T read(ResultSet row) throws SQLException; }
}
