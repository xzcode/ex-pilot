package io.execvori.storage;

import static io.execvori.control.remote.RemoteProtocol.*;
import io.execvori.control.remote.RemoteWorkerStore;
import io.execvori.control.access.RemoteAccessStore;
import io.execvori.control.engineering.EngineeringStore;
import io.execvori.control.engineering.EngineeringProtocol;
import io.execvori.control.teams.TeamStore;
import io.execvori.control.teams.TeamProtocol;
import static io.execvori.control.engineering.EngineeringProtocol.*;
import io.execvori.control.access.RemoteAccessProtocol.AuditAction;
import io.execvori.control.access.RemoteAccessProtocol.AuditEntry;
import io.execvori.control.access.RemoteAccessProtocol.AuditOutcome;
import io.execvori.control.access.RemoteAccessProtocol.Device;
import io.execvori.control.access.RemoteAccessProtocol.InvitationView;
import io.execvori.control.store.EventPage;
import io.execvori.control.store.ExecutionStore;
import io.execvori.control.store.AttachmentStore;
import io.execvori.control.store.TerminalStore;
import io.execvori.control.store.TerminalLease;
import io.execvori.control.store.IdempotencyRequest;
import io.execvori.control.store.RunCheckpoint;
import io.execvori.control.store.RunOperation;
import io.execvori.control.store.RunFollowUp;
import io.execvori.control.harness.HarnessMemory;
import static io.execvori.control.harness.HarnessMemory.*;
import io.execvori.control.store.WorkflowEvidence;
import io.execvori.control.store.WorkflowPlanSource;
import io.execvori.control.store.WorkflowIntegrationStore;
import io.execvori.control.WorkflowIntegration;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreException;
import io.execvori.control.store.StoreNotFoundException;
import io.execvori.domain.Approval;
import io.execvori.domain.ApprovalStatus;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.ManagedWorktree;
import io.execvori.domain.Project;
import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.domain.WorkspaceAuthorization;
import io.execvori.domain.WorkspaceExecutionGuard;
import io.execvori.domain.Workflow;
import io.execvori.domain.WorkflowNode;
import io.execvori.domain.WorkflowAttempt;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RuntimeEvent;
import io.execvori.runtime.spi.RuntimeCheckpoint;
import io.execvori.runtime.spi.RunImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.Set;
import java.util.Collections;
import java.util.HexFormat;

/**
 * Single-owner local SQLite store. One synchronized JDBC connection serializes transactions;
 * every state transition and its canonical event commit together before a method returns.
 */
public final class SqliteExecutionStore implements ExecutionStore, RemoteWorkerStore, RemoteAccessStore, EngineeringStore, TeamStore, WorkflowIntegrationStore, AttachmentStore, TerminalStore {
    private static final String CONTROL_SOURCE = "control";
    private static final java.time.format.DateTimeFormatter EVIDENCE_TIME = new java.time.format.DateTimeFormatterBuilder().appendInstant(9).toFormatter();
    private static final String WORKFLOW_RUN_ELIGIBLE = """
            AND (NOT EXISTS (SELECT 1 FROM workflow_attempts own WHERE own.run_id=r.id)
              OR EXISTS (SELECT 1 FROM workflow_nodes n JOIN workflows w ON w.id=n.workflow_id WHERE n.run_id=r.id
                AND w.cancellation_requested_at IS NULL
                AND NOT EXISTS (SELECT 1 FROM workflow_nodes peer JOIN runs pr ON pr.id=peer.run_id
                    WHERE peer.workflow_id=w.id AND pr.state IN ('FAILED','CANCELED','PAUSED'))
                AND NOT EXISTS (SELECT 1 FROM workflow_dependencies d
                    JOIN workflow_nodes prerequisite ON prerequisite.workflow_id=d.workflow_id AND prerequisite.node_key=d.dependency_key
                    JOIN runs dependency_run ON dependency_run.id=prerequisite.run_id
                    WHERE d.workflow_id=n.workflow_id AND d.node_key=n.node_key AND dependency_run.state<>'SUCCEEDED')
                AND (SELECT COUNT(*) FROM workflow_nodes active_node JOIN runs ar ON ar.id=active_node.run_id
                    WHERE active_node.workflow_id=w.id AND ar.state IN ('RUNNING','WAITING_APPROVAL','RECOVERING')) < w.max_concurrency))
            """;
    private final DatabaseLease lease;
    private final Connection connection;
    private final RemoteSqliteRepository remote;
    private final RemoteAccessSqliteRepository access;
    private final EngineeringSqliteRepository engineering;
    private final TeamSqliteRepository teams;
    private final HarnessMemorySqliteRepository harness;
    private final WorkflowIntegrationSqliteRepository integration;
    private final StorageMaintenance.SnapshotReceipt upgradeBackup;
    private final Object accessGate = new Object();
    private final EventCodec codec = new EventCodec();
    private boolean closed;

    public SqliteExecutionStore(Path dbPath) {
        DatabaseLease acquired = DatabaseLease.acquire(dbPath);
        Connection opened = null;
        try {
            Class.forName("org.sqlite.JDBC");
            StorageMaintenance.SnapshotReceipt beforeUpgrade = StorageMaintenance.prepareUpgrade(acquired.database());
            DatabaseLease.restrictPermissions(acquired.database());
            opened = DriverManager.getConnection("jdbc:sqlite:" + acquired.database().toUri());
            try (var statement = opened.createStatement()) {
                statement.execute("PRAGMA busy_timeout=5000");
                statement.execute("PRAGMA foreign_keys=ON");
                statement.execute("PRAGMA synchronous=FULL");
            }
            SchemaMigrator.migrate(opened);
            try (var statement = opened.createStatement()) { statement.execute("PRAGMA journal_mode=WAL"); }
            lease = acquired;
            connection = opened;
            upgradeBackup = beforeUpgrade;
            teams = new TeamSqliteRepository(opened);
            harness = new HarnessMemorySqliteRepository(opened);
            remote = new RemoteSqliteRepository(opened, teams);
            access = new RemoteAccessSqliteRepository(opened, teams);
            engineering = new EngineeringSqliteRepository(opened);
            integration = new WorkflowIntegrationSqliteRepository(opened);
            transaction(() -> {
                Instant now = Instant.now();
                integration.recover(now);
                // A persisted intent may have started a child just before the owner disappeared.
                // Never start, automatically release, or assume cleanup after process loss.
                update("UPDATE terminal_leases SET state='RECOVERY_REQUIRED',updated_at=? "
                        + "WHERE state IN ('RESERVED','ACTIVE')", now);
                return null;
            });
        } catch (SQLException | ClassNotFoundException | java.io.IOException | RuntimeException e) {
            if (opened != null) {
                try { opened.close(); } catch (SQLException suppressed) { e.addSuppressed(suppressed); }
            }
            try { acquired.close(); } catch (RuntimeException suppressed) { e.addSuppressed(suppressed); }
            if (e instanceof StoreException storeError) throw storeError;
            throw new StoreException("Cannot open the local execution database", e);
        }
    }

    /** Metadata only; does not inspect or export execution data. */
    public int schemaVersion() { return SchemaMigrator.currentVersion(); }

    public Optional<StorageMaintenance.SnapshotReceipt> upgradeBackup() { return Optional.ofNullable(upgradeBackup); }

    @Override public synchronized WorkflowIntegration saveWorkflowIntegration(WorkflowIntegration preview) { return transaction(() -> integration.save(preview)); }
    @Override public synchronized Optional<WorkflowIntegration> findWorkflowIntegration(UUID id) { return read(() -> integration.find(id)); }
    @Override public synchronized List<WorkflowIntegration> listWorkflowIntegrations(UUID workflowId, int limit, long offset) { return read(() -> { requireWorkflow(workflowId); return integration.list(workflowId, limit, offset); }); }
    @Override public synchronized WorkflowIntegration transitionWorkflowIntegration(UUID id, WorkflowIntegration.State expected, WorkflowIntegration.State next, String problem, Instant now) {
        return transaction(() -> {
            if (next == WorkflowIntegration.State.APPLYING) {
                WorkflowIntegration current = integration.find(id).orElseThrow(() -> new StoreNotFoundException("Workflow integration not found"));
                if (workspaceHasUnfinishedWork(Path.of(current.targetWorkspace()))) throw new StoreConflictException("The integration target is no longer idle");
            }
            return integration.transition(id, expected, next, problem, now);
        });
    }
    @Override public synchronized void recoverInterruptedWorkflowIntegrations(Instant now) { transaction(() -> { integration.recover(now); return null; }); }
    @Override public synchronized List<String> workflowIntegrationReservations() { return read(integration::reservations); }

    @Override
    public synchronized TerminalLease reserveTerminal(UUID id, WorkspaceAuthorization expected, Instant now) {
        Objects.requireNonNull(id); Objects.requireNonNull(expected); Objects.requireNonNull(now);
        return transaction(() -> {
            WorkspaceAuthorization grant = one("SELECT * FROM workspace_authorizations WHERE project_id=?",
                    this::authorizationRow, expected.projectId()).orElseThrow(() -> new StoreConflictException("Terminal requires a current workspace grant"));
            if (!grant.authorized() || !grant.equals(expected))
                throw new StoreConflictException("Terminal workspace authorization changed");
            Path requested = Path.of(grant.workspace());
            // The control service establishes filesystem identity before admission.
            if (!requested.isAbsolute() || !requested.normalize().equals(requested) || requested.getParent() == null)
                throw new IllegalArgumentException("Terminal requires a normalized absolute non-root workspace");
            requireManagedWorktreeReady(grant.projectId());
            requireManagedWorkspaceReady(requested);
            if (unfinishedRuns(grant.projectId()) || activeWorkflow(grant.projectId())
                    || workspaceHasUnfinishedWork(requested))
                throw new StoreConflictException("Finish or reconcile overlapping workspace work before opening a terminal");
            // Manual unrestricted shells have no team runtime or remote-worker execution contract.
            // Refuse governed paths, including aliases, rather than bypass a team policy.
            for (Path governed : rows("SELECT COALESCE(a.workspace,p.workspace) FROM projects p "
                    + "JOIN team_projects t ON t.project_id=p.id LEFT JOIN workspace_authorizations a ON a.project_id=p.id",
                    row -> Path.of(row.getString(1)))) {
                if (pathsOverlap(requested, governed))
                    throw new StoreConflictException("Manual terminals are not available in team-governed workspaces");
            }
            if (scalarLong("SELECT COUNT(*) FROM remote_bindings WHERE project_id=?", grant.projectId()) != 0)
                throw new StoreConflictException("Manual terminals require a local, unbound workspace");
            update("INSERT INTO terminal_leases(id,project_id,workspace,grant_revision,state,created_at,updated_at) "
                    + "VALUES(?,?,?,?,'RESERVED',?,?)", id, grant.projectId(), grant.workspace(), grant.updatedAt(), now, now);
            return requireTerminal(id);
        });
    }

    @Override
    public synchronized TerminalLease activateTerminal(UUID id, long pid, Instant processStartedAt, Instant now) {
        if (pid <= 0) throw new IllegalArgumentException("A verified process identity is required");
        Objects.requireNonNull(processStartedAt); Objects.requireNonNull(now);
        return transaction(() -> {
            TerminalLease lease = requireTerminal(id);
            if (lease.state() != TerminalLease.State.RESERVED) throw new StoreConflictException("Terminal intent is not reserved");
            WorkspaceAuthorization grant = one("SELECT * FROM workspace_authorizations WHERE project_id=?",
                    this::authorizationRow, lease.projectId()).orElseThrow(() -> new StoreConflictException("Terminal authorization is missing"));
            if (!grant.authorized() || !grant.workspace().equals(lease.workspace()) || !grant.updatedAt().equals(lease.grantRevision()))
                throw new StoreConflictException("Terminal authorization changed before process activation");
            update("UPDATE terminal_leases SET state='ACTIVE',process_id=?,process_started_at=?,updated_at=? WHERE id=?",
                    pid, processStartedAt, now, id);
            return requireTerminal(id);
        });
    }

    @Override
    public synchronized TerminalLease requireTerminalRecovery(UUID id, Instant now) {
        Objects.requireNonNull(now);
        return transaction(() -> {
            TerminalLease lease = requireTerminal(id);
            if (!lease.ownsWorkspace() || lease.state() == TerminalLease.State.RECOVERY_REQUIRED) return lease;
            update("UPDATE terminal_leases SET state='RECOVERY_REQUIRED',updated_at=? WHERE id=?", now, id);
            return requireTerminal(id);
        });
    }

    @Override
    public synchronized TerminalLease releaseTerminal(UUID id, TerminalLease.State expected,
            TerminalLease.Disposition disposition, Instant now) {
        Objects.requireNonNull(expected); Objects.requireNonNull(disposition); Objects.requireNonNull(now);
        return transaction(() -> {
            TerminalLease lease = requireTerminal(id);
            if (lease.state() != expected || !lease.ownsWorkspace())
                throw new StoreConflictException("Terminal ownership changed before closure");
            boolean allowed = switch (disposition) {
                case NOT_STARTED -> expected == TerminalLease.State.RESERVED;
                case OBSERVED_STOPPED -> expected == TerminalLease.State.ACTIVE;
                case OPERATOR_RECONCILED -> expected == TerminalLease.State.RECOVERY_REQUIRED;
            };
            if (!allowed) throw new StoreConflictException("Terminal closure does not match the retained ownership state");
            update("UPDATE terminal_leases SET state='RELEASED',disposition=?,updated_at=? WHERE id=?", disposition, now, id);
            return requireTerminal(id);
        });
    }

    @Override public synchronized Optional<TerminalLease> findTerminal(UUID id) {
        return read(() -> one("SELECT * FROM terminal_leases WHERE id=?", this::terminalRow, id));
    }

    @Override public synchronized List<TerminalLease> listTerminals(UUID projectId, int limit, long offset) {
        validatePage(limit, offset);
        return read(() -> {
            if (one("SELECT * FROM projects WHERE id=?", this::projectRow, projectId).isEmpty())
                throw new StoreNotFoundException("Project not found");
            return rows("SELECT * FROM terminal_leases WHERE project_id=? ORDER BY rowid DESC LIMIT ? OFFSET ?",
                    this::terminalRow, projectId, limit, offset);
        });
    }

    private TerminalLease requireTerminal(UUID id) throws SQLException {
        return one("SELECT * FROM terminal_leases WHERE id=?", this::terminalRow, id)
                .orElseThrow(() -> new StoreNotFoundException("Terminal ownership record not found"));
    }

    private TerminalLease terminalRow(ResultSet row) throws SQLException {
        long pid = row.getLong("process_id");
        Long processId = row.wasNull() ? null : pid;
        String born = row.getString("process_started_at"), disposition = row.getString("disposition");
        return new TerminalLease(UUID.fromString(row.getString("id")), UUID.fromString(row.getString("project_id")),
                row.getString("workspace"), Instant.parse(row.getString("grant_revision")),
                TerminalLease.State.valueOf(row.getString("state")), processId, born == null ? null : Instant.parse(born),
                Instant.parse(row.getString("created_at")), Instant.parse(row.getString("updated_at")),
                disposition == null ? null : TerminalLease.Disposition.valueOf(disposition));
    }

    private List<Path> terminalReservations() throws SQLException {
        return rows("SELECT workspace FROM terminal_leases WHERE state<>'RELEASED'", row -> Path.of(row.getString(1)));
    }

    private boolean reservedByTerminal(Path path) throws SQLException {
        return terminalReservations().stream().anyMatch(owned -> pathsOverlap(owned, path));
    }

    // Compare recorded paths as well as a live canonical spelling when one is available.
    // A retained reservation must still block its original path if it was moved or disappeared.
    static boolean pathsOverlap(Path first, Path second) {
        Path a = first.toAbsolutePath().normalize(), b = second.toAbsolutePath().normalize();
        if (a.startsWith(b) || b.startsWith(a)) return true;
        Path realA = canonicalIfAvailable(a), realB = canonicalIfAvailable(b);
        return realA.startsWith(realB) || realB.startsWith(realA)
                || a.startsWith(realB) || realB.startsWith(a) || b.startsWith(realA) || realA.startsWith(b);
    }

    private static Path canonicalIfAvailable(Path path) {
        try { return path.toRealPath(); }
        catch (java.io.IOException | SecurityException unavailable) { return path; }
    }

    @Override public Object remoteAccessGate() { return accessGate; }

    @Override public synchronized List<TeamProtocol.Team> listTeams(int limit, long offset) { return read(() -> teams.teams(limit, offset)); }
    @Override public synchronized Optional<TeamProtocol.Team> findTeam(UUID id) { return read(() -> teams.findTeam(id)); }
    @Override public synchronized TeamProtocol.Team createTeam(UUID id, String name, TeamProtocol.Policy policy, Instant now) { return transaction(() -> teams.create(id, name, policy, now)); }
    @Override public synchronized TeamProtocol.Change updateTeam(UUID id, long expected, String name, TeamProtocol.Status status, TeamProtocol.Policy policy, Instant now) { return transaction(() -> teams.updateTeam(id, expected, name, status, policy, now)); }
    @Override public synchronized List<TeamProtocol.ProjectAssignment> teamProjects(UUID teamId) { return read(() -> teams.projects(teamId)); }
    @Override public synchronized List<TeamProtocol.WorkerAssignment> teamWorkers(UUID teamId) { return read(() -> teams.workers(teamId)); }
    @Override public synchronized TeamProtocol.Change assignTeamProject(UUID teamId, UUID projectId, long expected, Instant now) { return transaction(() -> teams.assignProject(teamId, projectId, expected, now)); }
    @Override public synchronized TeamProtocol.Change assignTeamWorker(UUID teamId, UUID workerId, long expected, Instant now) { return transaction(() -> teams.assignWorker(teamId, workerId, expected, now)); }
    @Override public synchronized List<TeamProtocol.Member> listTeamMembers(UUID teamId, int limit, long offset) { return read(() -> teams.members(teamId, limit, offset)); }
    @Override public synchronized Optional<TeamProtocol.Member> findTeamMember(UUID memberId) { return read(() -> teams.findMember(memberId)); }
    @Override public synchronized TeamProtocol.Member createTeamMember(UUID id, UUID teamId, long expected, String name, io.execvori.control.access.RemoteAccessProtocol.Role role, List<UUID> projectIds, Instant now) { return transaction(() -> teams.createMember(id, teamId, expected, name, role, projectIds, now)); }
    @Override public synchronized TeamProtocol.Change revokeTeamMember(UUID teamId, UUID memberId, long expected, Instant now) { return transaction(() -> teams.revokeMember(teamId, memberId, expected, now)); }
    @Override public synchronized void createTeamAccessInvitation(UUID memberId, InvitationView invitation, String tokenHash, Instant now) { ensureOpen(); access.createTeamInvitation(memberId, invitation, tokenHash, now); }
    @Override public synchronized TeamProtocol.UsageReport teamUsage(UUID teamId, Instant from, Instant to, Instant asOf, int limit, long offset) { return read(() -> teams.usage(teamId, from, to, asOf, limit, offset)); }
    @Override public synchronized List<TeamProtocol.AuditEntry> teamAudit(UUID teamId, int limit, long offset) { return read(() -> teams.audits(teamId, limit, offset)); }
    @Override public synchronized void createAccessInvitation(InvitationView invitation, String tokenHash) { ensureOpen(); access.createInvitation(invitation, tokenHash); }
    @Override public synchronized List<InvitationView> listAccessInvitations(int limit, long offset) { ensureOpen(); return access.invitations(limit, offset); }
    @Override public synchronized InvitationView revokeAccessInvitation(UUID id, Instant now) { ensureOpen(); return access.revokeInvitation(id, now); }
    @Override public synchronized Device pairAccessInvitation(String tokenHash, UUID deviceId, String credentialHash, Instant now) { ensureOpen(); return access.pair(tokenHash, deviceId, credentialHash, now); }
    @Override public synchronized Optional<Device> authenticateAccess(String credentialHash, Instant now) { ensureOpen(); return access.authenticate(credentialHash, now); }
    @Override public synchronized List<Device> listAccessDevices(int limit, long offset) { ensureOpen(); return access.devices(limit, offset); }
    @Override public synchronized Device revokeAccessDevice(UUID id, UUID actor, AuditAction action, Instant now) { ensureOpen(); return access.revokeDevice(id, actor, action, now); }
    @Override public synchronized AuditEntry beginAccessAudit(UUID id, UUID deviceId, AuditAction action, UUID resourceId, Instant now) { ensureOpen(); return access.beginAudit(id, deviceId, action, resourceId, now); }
    @Override public synchronized void finishAccessAudit(UUID id, AuditOutcome outcome, Instant now) { ensureOpen(); access.finishAudit(id, outcome, now); }
    @Override public synchronized List<AuditEntry> listAccessAudit(int limit, long offset) { ensureOpen(); return access.audits(limit, offset); }

    @Override public synchronized Optional<Execution> findIdempotentEngineeringExecution(UUID projectId, String key, String fingerprint) { return read(() -> engineering.idempotentExecution(projectId, key, fingerprint)); }
    @Override public synchronized Optional<Execution> findExecution(UUID id) { return read(() -> engineering.execution(id)); }
    @Override public synchronized Optional<Execution> findExecutionForRun(UUID id) { return read(() -> engineering.executionForRun(id)); }
    @Override public synchronized List<Execution> listEngineeringExecutions(UUID projectId, int limit, long offset) { return read(() -> engineering.executions(projectId, limit, offset)); }
    @Override public synchronized Evidence saveEngineeringEvidence(Evidence evidence) { return transaction(() -> engineering.saveEvidence(evidence)); }
    @Override public synchronized Optional<Evidence> findEngineeringEvidence(UUID id) { return read(() -> engineering.evidence(id)); }
    @Override public synchronized Review reviewEngineeringExecution(UUID id, ReviewDecision decision, long expectedRevision, String evidenceSha256, String notes, Instant now) { return transaction(() -> engineering.review(id, decision, expectedRevision, evidenceSha256, notes, now)); }
    @Override public synchronized List<Review> listEngineeringReviews(UUID id, int limit, long offset) { return read(() -> engineering.reviews(id, limit, offset)); }
    @Override public synchronized Optional<Milestone> findIdempotentEngineeringMilestone(UUID projectId, String key, String fingerprint) { return read(() -> engineering.idempotentMilestone(projectId, key, fingerprint)); }
    @Override public synchronized Milestone createEngineeringMilestone(Milestone milestone, String key, String fingerprint) { return transaction(() -> engineering.createMilestone(milestone, key, fingerprint)); }
    @Override public synchronized Optional<Milestone> findEngineeringMilestone(UUID id) { return read(() -> engineering.milestone(id)); }
    @Override public synchronized List<Milestone> listEngineeringMilestones(UUID projectId, int limit, long offset) { return read(() -> engineering.milestones(projectId, limit, offset)); }
    @Override public synchronized MilestoneAcceptance acceptEngineeringMilestone(UUID id, UUID executionId, long expectedRevision, String notes, Instant now) { return transaction(() -> engineering.acceptMilestone(id, executionId, expectedRevision, notes, now)); }
    @Override public synchronized List<MilestoneAcceptance> listEngineeringMilestoneHistory(UUID id, int limit, long offset) { return read(() -> engineering.history(id, limit, offset)); }
    @Override public synchronized Reconciliation reconcileEngineeringExecution(UUID id, String notes, Instant now) { return transaction(() -> engineering.reconcile(id, notes, now)); }
    @Override public synchronized List<Reconciliation> listEngineeringReconciliations(UUID id, int limit, long offset) { return read(() -> engineering.reconciliations(id, limit, offset)); }

    /** The dedicated session, run and immutable plan become dispatchable in the same commit. */
    @Override public synchronized Execution createEngineeringExecution(Execution input, Session session, ManagedRun run, String key, String fingerprint) {
        Objects.requireNonNull(input); Objects.requireNonNull(session); Objects.requireNonNull(run);
        return transaction(() -> {
            Optional<Execution> previous = engineering.idempotentExecution(input.projectId(), key, fingerprint);
            if (previous.isPresent()) return previous.get();
            if (!input.projectId().equals(session.projectId()) || !input.sessionId().equals(session.id())
                    || !input.runId().equals(run.run().id()) || !session.id().equals(run.run().sessionId())
                    || !EngineeringProtocol.RUNTIME_ID.equals(session.runtimeId()) || run.previousRunId() != null
                    || !run.prompt().equals("engineering:" + input.id()) || !run.scenario().equals("normal")) {
                throw new IllegalArgumentException("The engineering session, attempt and immutable plan must match");
            }
            requireManagedWorktreeReady(input.projectId());
            WorkspaceAuthorization grant = one("SELECT * FROM workspace_authorizations WHERE project_id=?", this::authorizationRow, input.projectId())
                    .orElseThrow(() -> new StoreConflictException("Engineering execution requires an authorized workspace"));
            if (!grant.authorized() || !grant.workspace().equals(input.snapshot().workspace())) throw new StoreConflictException("Engineering workspace authorization changed before submission");
            Path requested = Path.of(grant.workspace());
            for (WorkspaceExecutionGuard guard : rows("SELECT * FROM workspace_execution_guards", this::guardRow)) {
                Path owned = Path.of(guard.workspace());
                if (requested.startsWith(owned) || owned.startsWith(requested)) throw new StoreConflictException("Engineering workspace has another owner or an unresolved guard");
            }
            update("INSERT INTO sessions(id,project_id,runtime_id,created_at) VALUES(?,?,?,?)", session.id(), session.projectId(), session.runtimeId(), session.createdAt());
            insertRun(run, false, true);
            return engineering.insertExecution(input, key, fingerprint);
        });
    }

    @Override public synchronized void createRemoteEnrollment(UUID id,String name,String hash,Instant expires,Instant now) { ensureOpen(); remote.createEnrollment(id,name,hash,expires,now); }
    @Override public synchronized Worker enrollRemote(String tokenHash,String credentialHash,Instant now) { ensureOpen(); return remote.enroll(tokenHash,credentialHash,now); }
    @Override public synchronized Optional<Worker> authenticateRemote(String hash) { ensureOpen(); return remote.authenticate(hash); }
    @Override public synchronized List<Worker> listRemoteWorkers(int limit,long offset) { ensureOpen(); return remote.workers(limit,offset); }
    @Override public synchronized Optional<Worker> findRemoteWorker(UUID id) { ensureOpen(); return remote.worker(id); }
    @Override public synchronized Worker helloRemote(UUID id,UUID boot,List<Workspace> workspaces,Instant now) { ensureOpen(); return remote.hello(id,boot,workspaces,now); }
    @Override public synchronized Worker revokeRemote(UUID id,Instant now) { ensureOpen(); return remote.revoke(id,now); }
    @Override public synchronized Optional<Binding> findRemoteBinding(UUID project) { ensureOpen(); return remote.binding(project); }
    @Override public synchronized Binding bindRemote(UUID project,UUID worker,String workspace,String runtime,Instant now) {
        read(() -> {
            Path root = one("SELECT COALESCE(a.workspace,p.workspace) FROM projects p LEFT JOIN workspace_authorizations a ON a.project_id=p.id WHERE p.id=?",
                    row -> Path.of(row.getString(1)), project).orElseThrow(() -> new StoreNotFoundException("Project not found"));
            if (reservedByTerminal(root)) throw new StoreConflictException("Close or reconcile the manual terminal before binding a Worker");
            return null;
        });
        return remote.bind(project,worker,workspace,runtime,now);
    }
    @Override public synchronized Optional<Lease> createRemoteLease(UUID run,UUID project,String prompt,Instant now,Duration duration) { ensureOpen(); return remote.offer(run,project,prompt,now,duration); }
    @Override public synchronized Optional<Lease> pollRemote(UUID worker,UUID boot,Instant now,Duration duration) { ensureOpen(); return remote.poll(worker,boot,now,duration); }
    @Override public synchronized Lease heartbeatRemote(UUID worker,UUID boot,UUID lease,long generation,Instant now,Duration duration) { ensureOpen(); return remote.heartbeat(worker,boot,lease,generation,now,duration); }
    @Override public synchronized FrameAck appendRemoteFrame(UUID worker,UUID boot,UUID lease,long generation,Frame frame,Instant now) { ensureOpen(); return remote.append(worker,boot,lease,generation,frame,now); }
    @Override public synchronized List<Lease> listRemoteLeases(UUID worker,int limit,long offset) { ensureOpen(); return remote.leases(worker,limit,offset); }
    @Override public synchronized Optional<Lease> findRemoteLease(UUID id) { ensureOpen(); return remote.lease(id); }
    @Override public synchronized Optional<Lease> findRemoteLeaseForRun(UUID run) { ensureOpen(); return remote.leaseForRun(run); }
    @Override public synchronized List<StoredFrame> remoteFrames(UUID id,long after,int limit) { ensureOpen(); return remote.frames(id,after,limit); }
    @Override public synchronized void processedRemoteFrame(UUID id,long sequence) { ensureOpen(); remote.processed(id,sequence); }
    @Override public synchronized void saveRemoteDecision(UUID id,Decision decision) { ensureOpen(); remote.decision(id,decision); }
    @Override public synchronized List<Decision> remoteDecisions(UUID id) { ensureOpen(); return remote.decisions(id); }
    @Override public synchronized Lease cancelRemoteLease(UUID id,Instant now,Duration duration) { ensureOpen(); return remote.cancel(id,now,duration); }
    @Override public synchronized Lease uncertainRemoteLease(UUID id,String reason,Instant now) { ensureOpen(); return remote.uncertainty(id,reason); }
    @Override public synchronized Lease reconcileRemoteLease(UUID id,Instant now) { ensureOpen(); return remote.reconcile(id); }
    @Override public synchronized void recoverRemoteLeases(Instant now) { ensureOpen(); remote.recover(); }
    @Override public synchronized void expireRemoteLeases(Instant now) { ensureOpen(); remote.expireAll(now); }

    @Override
    public synchronized Project createProject(Project project) {
        Objects.requireNonNull(project, "project");
        return transaction(() -> {
            update("INSERT INTO projects(id,name,workspace,created_at) VALUES(?,?,?,?)",
                    project.id(), project.name(), project.workspace(), project.createdAt());
            return project;
        });
    }

    @Override
    public synchronized Optional<Project> findProject(UUID id) {
        Objects.requireNonNull(id, "id");
        return read(() -> one("SELECT * FROM projects WHERE id=?", this::projectRow, id));
    }

    @Override
    public synchronized List<Project> listProjects(int limit, long offset) {
        validatePage(limit, offset);
        return read(() -> rows("SELECT * FROM projects ORDER BY rowid LIMIT ? OFFSET ?", this::projectRow, limit, offset));
    }

    @Override
    public synchronized Workflow createWorkflow(Workflow workflow, List<ManagedRun> runs,
                                                 String idempotencyKey, String fingerprint) {
        return createWorkflow(workflow, runs, idempotencyKey, fingerprint, null);
    }

    @Override
    public synchronized Workflow createWorkflow(Workflow workflow, List<ManagedRun> runs,
                                                 String idempotencyKey, String fingerprint, WorkflowPlanSource source) {
        Objects.requireNonNull(workflow, "workflow");
        List<ManagedRun> attempts = List.copyOf(runs);
        validateWorkflowKey(idempotencyKey, fingerprint);
        if (workflow.state() != Workflow.State.RUNNING || attempts.size() != workflow.nodes().size()) {
            throw new IllegalArgumentException("New workflow requires one queued attempt per node");
        }
        return transaction(() -> {
            Optional<Workflow> previous = idempotentWorkflow(workflow.projectId(), idempotencyKey, fingerprint);
            if (previous.isPresent()) return previous.get();
            if (one("SELECT * FROM projects WHERE id=?", this::projectRow, workflow.projectId()).isEmpty()) {
                throw new StoreNotFoundException("Parent project does not exist");
            }
            String common = null, base = null;
            var paths = new ArrayList<Path>();
            for (int index = 0; index < workflow.nodes().size(); index++) {
                WorkflowNode node = workflow.nodes().get(index);
                ManagedRun attempt = attempts.get(index);
                if (!node.runId().equals(attempt.run().id()) || !node.sessionId().equals(attempt.run().sessionId())
                        || node.runState() != RunState.QUEUED || attempt.previousRunId() != null) {
                    throw new IllegalArgumentException("Workflow node attempt metadata does not match");
                }
                Session session = one("SELECT * FROM sessions WHERE id=?", this::sessionRow, node.sessionId())
                        .orElseThrow(() -> new StoreNotFoundException("Node session does not exist"));
                ManagedWorktree worktree = one("SELECT * FROM managed_worktrees WHERE project_id=?", this::worktreeRow, node.projectId())
                        .orElseThrow(() -> new StoreConflictException("Every node requires a managed worktree"));
                WorkspaceAuthorization grant = one("SELECT * FROM workspace_authorizations WHERE project_id=?", this::authorizationRow, node.projectId())
                        .orElseThrow(() -> new StoreConflictException("Every node requires independent workspace authorization"));
                if (!session.projectId().equals(node.projectId()) || !session.runtimeId().equals(node.runtimeId())
                        || !worktree.parentProjectId().equals(workflow.projectId()) || worktree.state() != ManagedWorktree.State.READY
                        || !worktree.workspace().equals(node.workspace()) || !worktree.branch().equals(node.branch())
                        || !worktree.baseCommit().equals(node.baseCommit()) || !grant.authorized() || !grant.workspace().equals(node.workspace())) {
                    throw new StoreConflictException("Node workspace identity or authorization changed before graph creation");
                }
                if (common == null) { common = worktree.commonDirectory(); base = worktree.baseCommit(); }
                if (!common.equals(worktree.commonDirectory()) || !base.equals(worktree.baseCommit())) {
                    throw new StoreConflictException("Workflow nodes require one repository and exact common base commit");
                }
                if (scalarLong("SELECT COUNT(*) FROM workflow_attempts WHERE session_id=?", session.id()) != 0
                        || unfinishedRuns(node.projectId()) || activeWorkflow(node.projectId())
                        || one("SELECT * FROM workspace_execution_guards WHERE project_id=?", this::guardRow, node.projectId()).isPresent()) {
                    throw new StoreConflictException("Node workspace is reserved by unfinished work or an execution guard");
                }
                Path path = Path.of(node.workspace());
                if (paths.stream().anyMatch(old -> path.startsWith(old) || old.startsWith(path))) {
                    throw new StoreConflictException("Workflow node workspaces must not overlap");
                }
                paths.add(path);
                for (Path owned : activeWorkflowWorkspaces()) {
                    if (path.startsWith(owned) || owned.startsWith(path)) throw new StoreConflictException("Node workspace overlaps an active workflow");
                }
            }
            update("INSERT INTO workflows(id,project_id,name,max_concurrency,created_at,updated_at) VALUES(?,?,?,?,?,?)",
                    workflow.id(), workflow.projectId(), workflow.name(), workflow.maxConcurrency(), workflow.createdAt(), workflow.updatedAt());
            for (int index = 0; index < workflow.nodes().size(); index++) {
                WorkflowNode node = workflow.nodes().get(index);
                insertRun(attempts.get(index), true);
                update("INSERT INTO workflow_nodes(workflow_id,node_key,position,session_id,project_id,run_id,workspace,branch,base_commit,runtime_id) "
                                + "VALUES(?,?,?,?,?,?,?,?,?,?)", workflow.id(), node.key(), index, node.sessionId(), node.projectId(), node.runId(),
                        node.workspace(), node.branch(), node.baseCommit(), node.runtimeId());
                insertWorkflowAttempt(workflow.id(), node, 1, null, "Initial assignment", workflow.createdAt());
            }
            for (WorkflowNode node : workflow.nodes()) {
                for (int index = 0; index < node.dependsOn().size(); index++) {
                    update("INSERT INTO workflow_dependencies(workflow_id,node_key,dependency_key,position) VALUES(?,?,?,?)",
                            workflow.id(), node.key(), node.dependsOn().get(index), index);
                }
            }
            if (idempotencyKey != null) update("INSERT INTO workflow_idempotency(project_id,request_key,fingerprint,workflow_id) VALUES(?,?,?,?)",
                    workflow.projectId(), idempotencyKey, fingerprint, workflow.id());
            if (source != null) update("INSERT INTO workflow_plan_sources(workflow_id,source_run_id,source_sha256,plan_sha256,reviewed_at) VALUES(?,?,?,?,?)",
                    workflow.id(), source.sourceRunId(), source.sourceSha256(), source.planSha256(), source.reviewedAt());
            return requireWorkflow(workflow.id());
        });
    }

    @Override
    public synchronized Optional<Workflow> findIdempotentWorkflow(UUID projectId, String key, String fingerprint) {
        validateWorkflowKey(key, fingerprint);
        return read(() -> idempotentWorkflow(projectId, key, fingerprint));
    }

    private static void validateWorkflowKey(String key, String fingerprint) {
        if (key != null && !key.matches("[A-Za-z0-9._:-]{1,128}")) throw new IllegalArgumentException("Invalid workflow Idempotency-Key");
        if (fingerprint == null || !fingerprint.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("Workflow fingerprint must be SHA-256");
    }

    private Optional<Workflow> idempotentWorkflow(UUID projectId, String key, String fingerprint) throws SQLException {
        if (key == null) return Optional.empty();
        return one("SELECT workflow_id,fingerprint FROM workflow_idempotency WHERE project_id=? AND request_key=?", row -> {
            if (!fingerprint.equals(row.getString("fingerprint"))) throw new StoreConflictException("Idempotency-Key is already bound to a different workflow input");
            return requireWorkflow(UUID.fromString(row.getString("workflow_id")));
        }, projectId, key);
    }

    @Override
    public synchronized Optional<Workflow> findWorkflow(UUID id) {
        return read(() -> one("SELECT * FROM workflows WHERE id=?", this::workflowRow, id));
    }

    @Override
    public synchronized Optional<WorkflowPlanSource> findWorkflowPlanSource(UUID workflowId) {
        return read(() -> {
            requireWorkflow(workflowId);
            return one("SELECT * FROM workflow_plan_sources WHERE workflow_id=?", row -> new WorkflowPlanSource(
                    UUID.fromString(row.getString("source_run_id")), row.getString("source_sha256"),
                    row.getString("plan_sha256"), Instant.parse(row.getString("reviewed_at"))), workflowId);
        });
    }

    @Override
    public synchronized List<WorkflowAttempt> workflowAttempts(UUID workflowId, int limit, long offset) {
        validatePage(limit, offset);
        return read(() -> {
            requireWorkflow(workflowId);
            return rows("SELECT a.*,r.state,n.run_id AS current_run FROM workflow_attempts a JOIN runs r ON r.id=a.run_id "
                    + "JOIN workflow_nodes n ON n.workflow_id=a.workflow_id AND n.node_key=a.node_key "
                    + "WHERE a.workflow_id=? ORDER BY n.position,a.ordinal DESC LIMIT ? OFFSET ?", row -> new WorkflowAttempt(
                    row.getString("node_key"), row.getInt("ordinal"), UUID.fromString(row.getString("run_id")),
                    UUID.fromString(row.getString("session_id")), UUID.fromString(row.getString("project_id")),
                    row.getString("runtime_id"), row.getString("workspace"), row.getString("branch"), row.getString("base_commit"),
                    row.getString("source_run_id") == null ? null : UUID.fromString(row.getString("source_run_id")),
                    row.getString("reason"), Instant.parse(row.getString("created_at")),
                    row.getString("run_id").equals(row.getString("current_run")), RunState.valueOf(row.getString("state"))),
                    workflowId, limit, offset);
        });
    }

    @Override
    public synchronized long unfinishedRuntimeCount(String runtimeId) {
        return read(() -> scalarLong("SELECT COUNT(*) FROM runs r JOIN sessions s ON s.id=r.session_id WHERE s.runtime_id=? "
                + "AND r.state NOT IN ('SUCCEEDED','FAILED','CANCELED') AND NOT "
                + "(r.state='PAUSED' AND EXISTS(SELECT 1 FROM run_continuations c WHERE c.source_run_id=r.id))", runtimeId));
    }

    @Override
    public synchronized void validateWorkflowCandidate(UUID sessionId) {
        read(() -> {
            Session owner = one("SELECT * FROM sessions WHERE id=?", this::sessionRow, sessionId)
                    .orElseThrow(() -> new StoreNotFoundException("Candidate session not found"));
            teams.admit(new ManagedRun(Run.queued(UUID.randomUUID(), owner.id(), Instant.now()), "Collaboration admission preview", "normal", null), owner);
            return null;
        });
    }

    @Override
    public synchronized Optional<Workflow> findIdempotentWorkflowReplacement(UUID workflowId, String key, String fingerprint) {
        validateWorkflowKey(key, fingerprint);
        return read(() -> idempotentWorkflowReplacement(workflowId, key, fingerprint));
    }

    private Optional<Workflow> idempotentWorkflowReplacement(UUID workflowId, String key, String fingerprint) throws SQLException {
        if (key == null) return Optional.empty();
        return one("SELECT fingerprint FROM workflow_replacements WHERE workflow_id=? AND request_key=?", row -> {
            if (!fingerprint.equals(row.getString(1)))
                throw new StoreConflictException("Idempotency-Key is already bound to another workflow replacement");
            return requireWorkflow(workflowId);
        }, workflowId, key);
    }

    @Override
    public synchronized Workflow replaceWorkflowNode(UUID workflowId, String nodeKey, UUID expectedRunId,
            WorkflowNode replacement, ManagedRun attempt, String reason, String key, String fingerprint) {
        validateWorkflowKey(key, fingerprint);
        if (reason == null || reason.isBlank() || reason.length() > 2048 || reason.indexOf('\0') >= 0)
            throw new IllegalArgumentException("A reviewed replacement reason of 1..2048 characters is required");
        return transaction(() -> {
            var replay = idempotentWorkflowReplacement(workflowId, key, fingerprint);
            if (replay.isPresent()) return replay.get();
            Workflow workflow = requireWorkflow(workflowId);
            WorkflowNode previous = workflow.nodes().stream().filter(node -> node.key().equals(nodeKey)).findFirst()
                    .orElseThrow(() -> new StoreNotFoundException("Workflow node not found"));
            if (!previous.runId().equals(expectedRunId)) throw new StoreConflictException("The reviewed node attempt changed");
            if (scalarLong("SELECT COUNT(*) FROM workflows WHERE id=? AND cancellation_requested_at IS NOT NULL", workflowId) != 0)
                throw new StoreConflictException("A canceled workflow cannot accept replacement attempts");
            ManagedRun source = requireRun(expectedRunId);
            if (!Set.of(RunState.QUEUED, RunState.FAILED, RunState.CANCELED).contains(source.run().state())
                    || pendingOperationInternal(expectedRunId).isPresent()
                    || scalarLong("SELECT COUNT(*) FROM workspace_execution_guards WHERE project_id=?", previous.projectId()) != 0)
                throw new StoreConflictException("Only untouched queued or stopped failed/canceled attempts without uncertainty can be replaced");
            if (!previous.key().equals(replacement.key()) || !previous.dependsOn().equals(replacement.dependsOn())
                    || !replacement.runId().equals(attempt.run().id()) || !replacement.sessionId().equals(attempt.run().sessionId())
                    || replacement.runState() != RunState.QUEUED || attempt.previousRunId() != null
                    || !source.prompt().equals(attempt.prompt()) || !source.scenario().equals(attempt.scenario()))
                throw new IllegalArgumentException("A replacement must retain the exact task and graph dependencies");
            Session owner = one("SELECT * FROM sessions WHERE id=?", this::sessionRow, replacement.sessionId())
                    .orElseThrow(() -> new StoreNotFoundException("Replacement session not found"));
            ManagedWorktree target = one("SELECT * FROM managed_worktrees WHERE project_id=?", this::worktreeRow, replacement.projectId())
                    .orElseThrow(() -> new StoreConflictException("Replacement requires a managed worktree"));
            ManagedWorktree original = one("SELECT * FROM managed_worktrees WHERE project_id=?", this::worktreeRow, previous.projectId())
                    .orElseThrow(() -> new StoreConflictException("Source worktree identity is missing"));
            WorkspaceAuthorization grant = one("SELECT * FROM workspace_authorizations WHERE project_id=?", this::authorizationRow, target.projectId())
                    .orElseThrow(() -> new StoreConflictException("Replacement workspace requires its own authorization"));
            if (!owner.projectId().equals(target.projectId()) || !owner.runtimeId().equals(replacement.runtimeId())
                    || !target.parentProjectId().equals(workflow.projectId()) || target.state() != ManagedWorktree.State.READY
                    || !target.commonDirectory().equals(original.commonDirectory()) || !target.baseCommit().equals(previous.baseCommit())
                    || !target.workspace().equals(replacement.workspace()) || !target.branch().equals(replacement.branch())
                    || !target.baseCommit().equals(replacement.baseCommit()) || !grant.authorized() || !grant.workspace().equals(target.workspace())
                    || scalarLong("SELECT COUNT(*) FROM workflow_attempts WHERE session_id=?", owner.id()) != 0
                    || scalarLong("SELECT COUNT(*) FROM workflow_attempts WHERE workflow_id=? AND project_id=?", workflowId, target.projectId()) != 0
                    || workspaceHasUnfinishedWork(Path.of(target.workspace())))
                throw new StoreConflictException("Replacement requires a distinct idle authorized worktree at the same repository and base");
            Instant now = attempt.run().createdAt().isBefore(source.run().updatedAt()) ? source.run().updatedAt() : attempt.run().createdAt();
            if (source.run().state() == RunState.QUEUED) {
                update("UPDATE runs SET cancellation_requested_at=? WHERE id=?", now, expectedRunId);
                appendInternal(expectedRunId, UUID.randomUUID(), CONTROL_SOURCE, EventType.CANCELLATION_REQUESTED,
                        new EventPayload.CancellationRequested("Explicit workflow reassignment: " + reason), RunState.QUEUED, RunState.QUEUED, now);
                appendInternal(expectedRunId, UUID.randomUUID(), CONTROL_SOURCE, EventType.RUN_FINISHED,
                        new EventPayload.RunFinished(RunState.CANCELED, "Reassigned before runtime dispatch."), RunState.QUEUED, RunState.CANCELED, now);
            }
            insertRun(attempt, true);
            int ordinal = Math.toIntExact(scalarLong("SELECT COALESCE(MAX(ordinal),0)+1 FROM workflow_attempts WHERE workflow_id=? AND node_key=?", workflowId, nodeKey));
            insertWorkflowAttempt(workflowId, replacement, ordinal, expectedRunId, reason, now);
            update("UPDATE workflow_nodes SET session_id=?,project_id=?,run_id=?,workspace=?,branch=?,base_commit=?,runtime_id=? "
                    + "WHERE workflow_id=? AND node_key=? AND run_id=?", replacement.sessionId(), replacement.projectId(), replacement.runId(),
                    replacement.workspace(), replacement.branch(), replacement.baseCommit(), replacement.runtimeId(), workflowId, nodeKey, expectedRunId);
            update("UPDATE workflows SET updated_at=? WHERE id=?", now, workflowId);
            if (key != null) update("INSERT INTO workflow_replacements(workflow_id,request_key,fingerprint,run_id) VALUES(?,?,?,?)",
                    workflowId, key, fingerprint, replacement.runId());
            return requireWorkflow(workflowId);
        });
    }

    private void insertWorkflowAttempt(UUID workflowId, WorkflowNode node, int ordinal, UUID source, String reason, Instant now) throws SQLException {
        update("INSERT INTO workflow_attempts(workflow_id,node_key,ordinal,run_id,session_id,project_id,runtime_id,workspace,branch,base_commit,source_run_id,reason,created_at) "
                + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)", workflowId, node.key(), ordinal, node.runId(), node.sessionId(), node.projectId(), node.runtimeId(),
                node.workspace(), node.branch(), node.baseCommit(), source, reason, now);
    }

    @Override
    public synchronized List<Workflow> listWorkflows(UUID projectId, int limit, long offset) {
        validatePage(limit, offset);
        return read(() -> projectId == null
                ? rows("SELECT * FROM workflows ORDER BY rowid DESC LIMIT ? OFFSET ?", this::workflowRow, limit, offset)
                : rows("SELECT * FROM workflows WHERE project_id=? ORDER BY rowid DESC LIMIT ? OFFSET ?", this::workflowRow, projectId, limit, offset));
    }

    @Override
    public synchronized Optional<UUID> workflowForRun(UUID runId) {
        return read(() -> one("SELECT workflow_id FROM workflow_attempts WHERE run_id=?", row -> UUID.fromString(row.getString(1)), runId));
    }

    @Override
    public synchronized boolean workflowOwnsSession(UUID sessionId) {
        return read(() -> scalarLong("SELECT COUNT(*) FROM workflow_attempts WHERE session_id=?", sessionId) != 0);
    }

    @Override
    public synchronized boolean hasActiveWorkflow(UUID projectId) {
        return read(() -> activeWorkflow(projectId));
    }

    @Override
    public synchronized boolean workflowOwnsProject(UUID workflowId, UUID projectId) {
        return read(() -> scalarLong("SELECT COUNT(*) FROM workflow_attempts WHERE workflow_id=? AND project_id=?", workflowId, projectId) != 0);
    }

    private boolean activeWorkflow(UUID projectId) throws SQLException {
        return scalarLong("SELECT COUNT(*) FROM workflow_attempts n WHERE n.project_id=? AND EXISTS "
                + "(SELECT 1 FROM workflow_nodes all_nodes JOIN runs r ON r.id=all_nodes.run_id "
                + "WHERE all_nodes.workflow_id=n.workflow_id AND r.state NOT IN ('SUCCEEDED','FAILED','CANCELED'))", projectId) != 0;
    }

    private List<Path> activeWorkflowWorkspaces() throws SQLException {
        return rows("SELECT DISTINCT n.workspace FROM workflow_attempts n WHERE EXISTS "
                + "(SELECT 1 FROM workflow_nodes all_nodes JOIN runs r ON r.id=all_nodes.run_id "
                + "WHERE all_nodes.workflow_id=n.workflow_id AND r.state NOT IN ('SUCCEEDED','FAILED','CANCELED'))",
                row -> Path.of(row.getString(1)));
    }

    private boolean reservedByWorkflow(Path requested, UUID allowedProject) throws SQLException {
        List<Path> reserved = rows("SELECT DISTINCT n.workspace FROM workflow_attempts n WHERE "
                + (allowedProject == null ? "" : "n.project_id<>? AND ")
                + "EXISTS (SELECT 1 FROM workflow_nodes all_nodes JOIN runs r ON r.id=all_nodes.run_id "
                + "WHERE all_nodes.workflow_id=n.workflow_id AND r.state NOT IN ('SUCCEEDED','FAILED','CANCELED'))",
                row -> Path.of(row.getString(1)), allowedProject == null ? new Object[0] : new Object[] { allowedProject });
        return reserved.stream().anyMatch(owned -> requested.startsWith(owned) || owned.startsWith(requested));
    }

    @Override
    public synchronized Workflow requestWorkflowCancellation(UUID workflowId, Instant now) {
        return transaction(() -> {
            Workflow current = requireWorkflow(workflowId);
            if (current.state() == Workflow.State.CANCELED) return current;
            Instant time = now.isBefore(current.updatedAt()) ? current.updatedAt() : now;
            update("UPDATE workflows SET cancellation_requested_at=COALESCE(cancellation_requested_at,?),updated_at=? WHERE id=?", time, time, workflowId);
            // Freeze and remove every not-yet-started node atomically. A crash after this commit
            // cannot leave queued successors runnable or accidentally restart canceled work.
            for (WorkflowNode node : current.nodes()) {
                ManagedRun run = requireRun(node.runId());
                if (run.run().state().isTerminal()) continue;
                if (run.cancellationRequestedAt() == null) {
                    update("UPDATE runs SET cancellation_requested_at=? WHERE id=?", time, node.runId());
                    appendInternal(node.runId(), UUID.randomUUID(), CONTROL_SOURCE, EventType.CANCELLATION_REQUESTED,
                            new EventPayload.CancellationRequested("Workflow cancellation requested; dependent dispatch is frozen."),
                            run.run().state(), run.run().state(), time);
                }
                if (run.run().state() == RunState.QUEUED) {
                    appendInternal(node.runId(), UUID.randomUUID(), CONTROL_SOURCE, EventType.RUN_FINISHED,
                            new EventPayload.RunFinished(RunState.CANCELED, "Workflow canceled before this node started."),
                            RunState.QUEUED, RunState.CANCELED, time);
                }
            }
            return requireWorkflow(workflowId);
        });
    }

    @Override
    public synchronized WorkflowEvidence saveWorkflowEvidence(UUID workflowId, String content, String sha256, Instant now) {
        if (content == null || content.getBytes(StandardCharsets.UTF_8).length > 4 * 1024 * 1024 || !checksum(content).equals(sha256)) {
            throw new IllegalArgumentException("Evidence must be bounded UTF-8 content with its exact SHA-256");
        }
        return transaction(() -> {
            Workflow workflow = requireWorkflow(workflowId);
            for (WorkflowNode node : workflow.nodes()) {
                if (!node.runState().isTerminal() || unfinishedRuns(node.projectId())
                        || reservedByTerminal(Path.of(node.workspace()))
                        || one("SELECT * FROM workspace_execution_guards WHERE project_id=?", this::guardRow, node.projectId()).isPresent()) {
                    throw new StoreConflictException("Verification evidence requires ended attempts and idle reconciled workspaces");
                }
            }
            update("INSERT INTO workflow_evidence(workflow_id,content,sha256,created_at) VALUES(?,?,?,?) "
                    + "ON CONFLICT(workflow_id,sha256) DO NOTHING",
                    workflowId, content, sha256, EVIDENCE_TIME.format(now));
            return one("SELECT * FROM workflow_evidence WHERE workflow_id=? AND sha256=?", this::workflowEvidenceRow, workflowId, sha256).orElseThrow();
        });
    }

    @Override
    public synchronized Optional<WorkflowEvidence> findWorkflowEvidence(UUID workflowId) {
        return read(() -> {
            requireWorkflow(workflowId);
            return one("SELECT * FROM workflow_evidence WHERE workflow_id=? ORDER BY created_at DESC,rowid DESC LIMIT 1", this::workflowEvidenceRow, workflowId);
        });
    }

    @Override
    public synchronized List<WorkflowEvidence> listWorkflowEvidence(UUID workflowId, int limit, long offset) {
        validatePage(limit, offset);
        return read(() -> {
            requireWorkflow(workflowId);
            return rows("SELECT * FROM workflow_evidence WHERE workflow_id=? ORDER BY created_at DESC,rowid DESC LIMIT ? OFFSET ?",
                    this::workflowEvidenceRow, workflowId, limit, offset);
        });
    }

    @Override
    public synchronized ManagedWorktree createManagedWorktree(ManagedWorktree worktree, Project project, Session session) {
        Objects.requireNonNull(worktree, "worktree");
        if (worktree.state() != ManagedWorktree.State.CREATING || !worktree.projectId().equals(project.id())
                || !worktree.sessionId().equals(session.id()) || !session.projectId().equals(project.id())
                || !worktree.workspace().equals(project.workspace().toString())) {
            throw new IllegalArgumentException("Managed worktree creation requires matching project/session metadata");
        }
        return transaction(() -> {
            Path requested = Path.of(worktree.workspace());
            if (reservedByTerminal(requested)) throw new StoreConflictException("The destination overlaps a manual terminal reservation");
            for (WorkspaceAuthorization grant : rows("SELECT * FROM workspace_authorizations WHERE authorized=1",
                    this::authorizationRow)) {
                Path owned = Path.of(grant.workspace());
                if (requested.startsWith(owned) || owned.startsWith(requested)) {
                    throw new StoreConflictException("The destination overlaps an authorized workspace");
                }
            }
            for (WorkspaceExecutionGuard guard : rows("SELECT * FROM workspace_execution_guards", this::guardRow)) {
                Path owned = Path.of(guard.workspace());
                if (requested.startsWith(owned) || owned.startsWith(requested)) {
                    throw new StoreConflictException("The destination overlaps an execution guard");
                }
            }
            for (ManagedWorktree existing : rows("SELECT * FROM managed_worktrees WHERE state<>'REMOVED'", this::worktreeRow)) {
                Path owned = Path.of(existing.workspace());
                if (requested.startsWith(owned) || owned.startsWith(requested)) {
                    throw new StoreConflictException("The destination overlaps another managed worktree");
                }
            }
            update("INSERT INTO projects(id,name,workspace,created_at) VALUES(?,?,?,?)",
                    project.id(), project.name(), project.workspace(), project.createdAt());
            update("INSERT INTO sessions(id,project_id,runtime_id,created_at) VALUES(?,?,?,?)",
                    session.id(), session.projectId(), session.runtimeId(), session.createdAt());
            update("INSERT INTO managed_worktrees(id,parent_project_id,project_id,session_id,workspace,branch,base_commit,"
                    + "common_directory,state,problem,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
                    worktree.id(), worktree.parentProjectId(), worktree.projectId(), worktree.sessionId(), worktree.workspace(),
                    worktree.branch(), worktree.baseCommit(), worktree.commonDirectory(), worktree.state(), worktree.problem(),
                    worktree.createdAt(), worktree.updatedAt());
            teams.inheritProject(worktree.parentProjectId(), project.id(), worktree.createdAt());
            return worktree;
        });
    }

    @Override
    public synchronized Optional<ManagedWorktree> findManagedWorktree(UUID id) {
        return read(() -> one("SELECT * FROM managed_worktrees WHERE id=?", this::worktreeRow, id));
    }

    @Override
    public synchronized Optional<ManagedWorktree> findManagedWorktreeForProject(UUID projectId) {
        return read(() -> one("SELECT * FROM managed_worktrees WHERE project_id=?", this::worktreeRow, projectId));
    }

    @Override
    public synchronized List<ManagedWorktree> listManagedWorktrees(UUID parentProjectId, int limit, long offset) {
        validatePage(limit, offset);
        return read(() -> rows("SELECT * FROM managed_worktrees WHERE parent_project_id=? ORDER BY rowid LIMIT ? OFFSET ?",
                this::worktreeRow, parentProjectId, limit, offset));
    }

    @Override
    public synchronized ManagedWorktree transitionManagedWorktree(UUID id, ManagedWorktree.State expected,
            ManagedWorktree.State next, String problem, Instant now) {
        return transaction(() -> {
            ManagedWorktree current = one("SELECT * FROM managed_worktrees WHERE id=?", this::worktreeRow, id)
                    .orElseThrow(() -> new StoreNotFoundException("Managed worktree not found"));
            if (current.state() != expected || !expected.canTransitionTo(next)) {
                throw new StoreConflictException("Managed worktree state changed");
            }
            if (next == ManagedWorktree.State.REMOVING) {
                if (unfinishedRuns(current.projectId()) || workspaceHasUnfinishedWork(Path.of(current.workspace()))) {
                    throw new StoreConflictException("Finish queued/active work and reconcile execution guards before removal");
                }
            }
            if (next != ManagedWorktree.State.READY) {
                update("UPDATE workspace_authorizations SET authorized=0,updated_at=? WHERE project_id=?", now, current.projectId());
            }
            update("UPDATE managed_worktrees SET state=?,problem=?,updated_at=? WHERE id=?", next, problem, now, id);
            return current.transition(next, problem, now);
        });
    }

    @Override
    public synchronized void recoverInterruptedWorktrees(Instant now) {
        transaction(() -> {
            update("UPDATE workspace_authorizations SET authorized=0,updated_at=? WHERE project_id IN "
                    + "(SELECT project_id FROM managed_worktrees WHERE state IN ('CREATING','REMOVING'))", now);
            update("UPDATE managed_worktrees SET state='RECOVERY_REQUIRED',problem=?,updated_at=? "
                    + "WHERE state IN ('CREATING','REMOVING')", "Process stopped during a worktree operation; inspect and reconcile before use", now);
            return null;
        });
    }

    @Override
    public synchronized boolean hasUnfinishedRuns(UUID projectId) {
        return read(() -> unfinishedRuns(projectId));
    }

    @Override
    public synchronized boolean hasUnfinishedWorkspaceWork(String canonicalWorkspace) {
        return hasUnfinishedWorkspaceWork(canonicalWorkspace, null);
    }

    @Override
    public synchronized boolean hasUnfinishedWorkspaceWork(String canonicalWorkspace, UUID ignoredIntegrationId) {
        Path requested = Path.of(canonicalWorkspace);
        if (!requested.isAbsolute() || !requested.normalize().equals(requested)) {
            throw new IllegalArgumentException("Workspace inspection requires a normalized absolute path");
        }
        return read(() -> workspaceHasUnfinishedWork(requested, ignoredIntegrationId));
    }

    private boolean workspaceHasUnfinishedWork(Path requested) throws SQLException {
        return workspaceHasUnfinishedWork(requested, null);
    }

    private boolean workspaceHasUnfinishedWork(Path requested, UUID ignoredIntegrationId) throws SQLException {
        if (reservedByTerminal(requested)) return true;
        for (WorkspaceExecutionGuard guard : rows("SELECT * FROM workspace_execution_guards", this::guardRow)) {
            Path owned = Path.of(guard.workspace());
            if (requested.startsWith(owned) || owned.startsWith(requested)) return true;
        }
        if (reservedByWorkflow(requested, null)) return true;
        if (reservedByIntegration(requested, ignoredIntegrationId)) return true;
        // Grants retain the canonical path even after revocation. Never replace it with an
        // alias's metadata path or infer that a paused run stopped owning its workspace.
        List<Path> pending = rows("SELECT DISTINCT COALESCE(a.workspace,p.workspace) FROM projects p "
                + "JOIN sessions s ON s.project_id=p.id JOIN runs r ON r.session_id=s.id "
                + "LEFT JOIN workspace_authorizations a ON a.project_id=p.id "
                + "WHERE r.state NOT IN ('SUCCEEDED','FAILED','CANCELED') "
                + "AND NOT (r.state='PAUSED' AND EXISTS (SELECT 1 FROM run_continuations c WHERE c.source_run_id=r.id))",
                row -> Path.of(row.getString(1)));
        return pending.stream().anyMatch(owned -> pathsOverlap(requested, owned));
    }

    private boolean reservedByIntegration(Path requested, UUID ignoredIntegrationId) throws SQLException {
        List<Path> paths = rows("SELECT target_workspace FROM workflow_integrations WHERE state IN ('APPLYING','RECOVERY_REQUIRED')"
                + (ignoredIntegrationId == null ? "" : " AND id<>?"), row -> Path.of(row.getString(1)),
                ignoredIntegrationId == null ? new Object[0] : new Object[] { ignoredIntegrationId });
        return paths.stream().anyMatch(owned -> requested.startsWith(owned) || owned.startsWith(requested));
    }

    private boolean unfinishedRuns(UUID projectId) throws SQLException {
        return scalarLong("SELECT COUNT(*) FROM runs r JOIN sessions s ON s.id=r.session_id "
                + "WHERE s.project_id=? AND r.state NOT IN ('SUCCEEDED','FAILED','CANCELED') "
                + "AND NOT (r.state='PAUSED' AND EXISTS (SELECT 1 FROM run_continuations c WHERE c.source_run_id=r.id))",
                projectId) != 0;
    }

    private void requireManagedWorktreeReady(UUID projectId) throws SQLException {
        Optional<ManagedWorktree> managed = one("SELECT * FROM managed_worktrees WHERE project_id=?", this::worktreeRow, projectId);
        if (managed.isPresent() && managed.get().state() != ManagedWorktree.State.READY) {
            throw new StoreConflictException("Managed worktree is not ready; reconcile it or retain its history without running work");
        }
        Optional<Project> project = one("SELECT * FROM projects WHERE id=?", this::projectRow, projectId);
        if (project.isPresent()) {
            Path workspace = one("SELECT workspace FROM workspace_authorizations WHERE project_id=?",
                    row -> Path.of(row.getString(1)), projectId).orElse(project.get().workspace());
            requireManagedWorkspaceReady(workspace);
        }
    }

    private void requireManagedWorkspaceReady(Path requested) throws SQLException {
        // The committed operation intent reserves the actual path, including independently
        // registered aliases. This closes the remove-versus-admission/claim transaction race.
        for (ManagedWorktree worktree : rows("SELECT * FROM managed_worktrees WHERE state IN ('CREATING','REMOVING','RECOVERY_REQUIRED')",
                this::worktreeRow)) {
            Path owned = Path.of(worktree.workspace());
            if (requested.startsWith(owned) || owned.startsWith(requested)) {
                throw new StoreConflictException("An overlapping managed worktree operation must be reconciled before this workspace can run work");
            }
        }
    }

    @Override
    public Object workspaceDirectoryIdentity(Path root) throws java.io.IOException {
        if (System.getProperty("os.name", "").startsWith("Windows"))
            return WindowsWorkspaceIdentity.read(root);
        return ExecutionStore.super.workspaceDirectoryIdentity(root);
    }

    @Override
    public synchronized Optional<WorkspaceAuthorization> findWorkspaceAuthorization(UUID projectId) {
        return read(() -> one("SELECT * FROM workspace_authorizations WHERE project_id=?",
                this::authorizationRow, projectId));
    }

    @Override
    public synchronized WorkspaceAuthorization saveWorkspaceAuthorization(WorkspaceAuthorization authorization) {
        Objects.requireNonNull(authorization, "authorization");
        Objects.requireNonNull(authorization.updatedAt(), "updatedAt");
        return transaction(() -> {
            if (one("SELECT * FROM projects WHERE id=?", this::projectRow, authorization.projectId()).isEmpty()) {
                throw new StoreNotFoundException("Project does not exist");
            }
            if (authorization.authorized()) {
                requireManagedWorktreeReady(authorization.projectId());
                Path requested = Path.of(authorization.workspace());
                if (!requested.isAbsolute()) throw new StoreConflictException("Workspace grant must be absolute");
                requireManagedWorkspaceReady(requested);
                if (reservedByTerminal(requested))
                    throw new StoreConflictException("Close or reconcile the overlapping terminal before changing workspace authorization");
                if (reservedByWorkflow(requested, authorization.projectId())) {
                    throw new StoreConflictException("An active workflow reserves this canonical workspace, including its completed nodes; another project cannot authorize it");
                }
                for (WorkspaceExecutionGuard guard : rows("SELECT * FROM workspace_execution_guards", this::guardRow)) {
                    Path guarded = Path.of(guard.workspace());
                    if ((requested.startsWith(guarded) || guarded.startsWith(requested))
                            && requireRun(guard.runId()).run().state() == RunState.PAUSED) {
                        throw new StoreConflictException("Interrupted workspace execution must be reconciled before authorization");
                    }
                }
                for (WorkspaceAuthorization existing : rows(
                        "SELECT * FROM workspace_authorizations WHERE authorized=1 AND project_id<>?",
                        this::authorizationRow, authorization.projectId())) {
                    Path owned = Path.of(existing.workspace());
                    if (requested.startsWith(owned) || owned.startsWith(requested)) {
                        throw new StoreConflictException("Another project already authorizes an overlapping workspace");
                    }
                }
            }
            update("INSERT INTO workspace_authorizations(project_id,workspace,authorized,updated_at) VALUES(?,?,?,?) "
                    + "ON CONFLICT(project_id) DO UPDATE SET workspace=excluded.workspace,authorized=excluded.authorized,updated_at=excluded.updated_at",
                    authorization.projectId(), authorization.workspace(), authorization.authorized() ? 1 : 0, authorization.updatedAt());
            if (!authorization.authorized()) {
                // Revocation invalidates input/start authority; live cleanup belongs to the
                // terminal owner, and the reservation remains held until explicit reconciliation.
                update("UPDATE terminal_leases SET state='RECOVERY_REQUIRED',updated_at=? "
                        + "WHERE project_id=? AND state IN ('RESERVED','ACTIVE')", authorization.updatedAt(), authorization.projectId());
            }
            return authorization;
        });
    }

    @Override
    public synchronized Optional<WorkspaceExecutionGuard> findWorkspaceGuard(UUID projectId) {
        return read(() -> one("SELECT * FROM workspace_execution_guards WHERE project_id=?", this::guardRow, projectId));
    }

    @Override
    public synchronized WorkspaceExecutionGuard reconcileWorkspaceGuard(UUID projectId, UUID runId) {
        return transaction(() -> {
            if (engineering.executionForRun(runId).isPresent()) throw new StoreConflictException("Engineering effects require the dedicated stopped-process and target reconciliation");
            WorkspaceExecutionGuard guard = one("SELECT * FROM workspace_execution_guards WHERE project_id=?",
                    this::guardRow, projectId).orElseThrow(() -> new StoreNotFoundException("Workspace guard not found"));
            if (!guard.runId().equals(runId) || requireRun(runId).run().state() != RunState.PAUSED) {
                throw new StoreConflictException("Only the matching paused execution guard can be reconciled");
            }
            update("DELETE FROM workspace_execution_guards WHERE project_id=? AND run_id=?", projectId, runId);
            return guard;
        });
    }

    @Override
    public synchronized Optional<RuntimeEvent> runtimeStartEvent(UUID runId) {
        return read(() -> one("SELECT * FROM events WHERE run_id=? AND type='RUNTIME_STARTED' ORDER BY sequence DESC LIMIT 1",
                this::eventRow, runId));
    }

    @Override
    public synchronized Session createSession(Session session) {
        Objects.requireNonNull(session, "session");
        if (EngineeringProtocol.RUNTIME_ID.equals(session.runtimeId())) throw new StoreConflictException("Engineering sessions are created only with an immutable engineering plan");
        return transaction(() -> {
            requireManagedWorktreeReady(session.projectId());
            if (one("SELECT * FROM projects WHERE id=?", this::projectRow, session.projectId()).isEmpty()) {
                throw new StoreNotFoundException("Project does not exist");
            }
            update("INSERT INTO sessions(id,project_id,runtime_id,created_at) VALUES(?,?,?,?)",
                    session.id(), session.projectId(), session.runtimeId(), session.createdAt());
            return session;
        });
    }

    @Override
    public synchronized Optional<Session> findSession(UUID id) {
        Objects.requireNonNull(id, "id");
        return read(() -> one("SELECT * FROM sessions WHERE id=?", this::sessionRow, id));
    }

    @Override
    public synchronized List<Session> listSessions(UUID projectId, int limit, long offset) {
        Objects.requireNonNull(projectId, "projectId");
        validatePage(limit, offset);
        return read(() -> rows("SELECT * FROM sessions WHERE project_id=? ORDER BY rowid LIMIT ? OFFSET ?",
                this::sessionRow, projectId, limit, offset));
    }

    private static final String ATTACHMENT_METADATA = "session_id,id,name,declared_media_type,sha256,size_bytes,created_at";

    private void requireAttachmentSession(UUID sessionId) throws SQLException {
        Objects.requireNonNull(sessionId, "sessionId");
        if (scalarLong("SELECT COUNT(*) FROM sessions WHERE id=?", sessionId) != 1)
            throw new StoreNotFoundException("Session does not exist");
    }

    private AttachmentStore.Metadata attachmentRow(ResultSet row) throws SQLException {
        return new AttachmentStore.Metadata(UUID.fromString(row.getString("session_id")),
                UUID.fromString(row.getString("id")), row.getString("name"), row.getString("declared_media_type"),
                row.getString("sha256"), row.getLong("size_bytes"), Instant.parse(row.getString("created_at")));
    }

    @Override
    public synchronized AttachmentStore.Metadata stageAttachment(UUID sessionId, UUID id, String name,
            String declaredMediaType, String expectedSha256, byte[] content, Instant now, AttachmentStore.Limits limits) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(now, "now");
        Objects.requireNonNull(limits, "limits");
        AttachmentStore.validateName(name);
        AttachmentStore.validateMediaType(declaredMediaType);
        if (content == null || content.length == 0 || content.length > limits.maxFileBytes())
            throw new IllegalArgumentException("Attachment must be nonempty and within the configured file limit");
        byte[] snapshot = content.clone();
        String actual = AttachmentStore.sha256(snapshot);
        if (!actual.equals(expectedSha256))
            throw new IllegalArgumentException("Attachment SHA-256 does not match the uploaded bytes");
        return transaction(() -> {
            requireAttachmentSession(sessionId);
            var previous = one("SELECT " + ATTACHMENT_METADATA + " FROM session_attachments WHERE session_id=? AND id=?",
                    this::attachmentRow, sessionId, id);
            if (previous.isPresent()) {
                var saved = previous.get();
                if (!saved.name().equals(name) || !saved.declaredMediaType().equals(declaredMediaType)
                        || !saved.sha256().equals(actual) || saved.sizeBytes() != snapshot.length)
                    throw new StoreConflictException("Attachment identity already belongs to different content");
                return saved;
            }
            long sessionBytes = scalarLong("SELECT COALESCE(SUM(size_bytes),0) FROM session_attachments WHERE session_id=?", sessionId);
            long totalBytes = scalarLong("SELECT COALESCE(SUM(size_bytes),0) FROM session_attachments");
            long sessionCount = scalarLong("SELECT COUNT(*) FROM session_attachments WHERE session_id=?", sessionId);
            if (snapshot.length > limits.maxSessionBytes() - sessionBytes
                    || snapshot.length > limits.maxTotalBytes() - totalBytes
                    || sessionCount >= limits.maxSessionCount())
                throw new StoreConflictException("Configured attachment storage budget exceeded");
            update("INSERT INTO session_attachments(session_id,id,name,declared_media_type,sha256,size_bytes,created_at,content) VALUES(?,?,?,?,?,?,?,?)",
                    sessionId, id, name, declaredMediaType, actual, snapshot.length, now, snapshot);
            return new AttachmentStore.Metadata(sessionId, id, name, declaredMediaType, actual, snapshot.length, now);
        });
    }

    @Override
    public synchronized List<AttachmentStore.Metadata> listAttachments(UUID sessionId, int limit, long offset) {
        validatePage(limit, offset);
        return read(() -> {
            requireAttachmentSession(sessionId);
            return rows("SELECT " + ATTACHMENT_METADATA + " FROM session_attachments WHERE session_id=? ORDER BY rowid DESC LIMIT ? OFFSET ?",
                    this::attachmentRow, sessionId, limit, offset);
        });
    }

    @Override
    public synchronized AttachmentStore.Content readAttachment(UUID sessionId, UUID id) {
        Objects.requireNonNull(id, "id");
        return read(() -> {
            requireAttachmentSession(sessionId);
            return one("SELECT " + ATTACHMENT_METADATA + ",content FROM session_attachments WHERE session_id=? AND id=?", row -> {
                var metadata = attachmentRow(row);
                byte[] bytes = row.getBytes("content");
                if (bytes == null || bytes.length != metadata.sizeBytes() || !AttachmentStore.sha256(bytes).equals(metadata.sha256()))
                    throw new StoreException("Stored attachment integrity check failed");
                return new AttachmentStore.Content(metadata, bytes);
            }, sessionId, id).orElseThrow(() -> new StoreNotFoundException("Attachment does not exist in this session"));
        });
    }

    @Override
    public synchronized void deleteStagedAttachment(UUID sessionId, UUID id) {
        Objects.requireNonNull(id, "id");
        transaction(() -> {
            requireAttachmentSession(sessionId);
            if (scalarLong("SELECT COUNT(*) FROM run_image_attachments WHERE session_id=? AND attachment_id=?", sessionId, id) != 0)
                throw new StoreConflictException("An attachment bound to task history cannot be deleted");
            if (update("DELETE FROM session_attachments WHERE session_id=? AND id=?", sessionId, id) != 1)
                throw new StoreNotFoundException("Attachment does not exist in this session");
            return null;
        });
    }

    private List<RunImage> reviewedImages(UUID sessionId, List<AttachmentStore.Reference> references) throws SQLException {
        var refs = AttachmentStore.validateReferences(references);
        List<RunImage> images = new ArrayList<>();
        long bytes = 0;
        for (var reference : refs) {
            var metadata = one("SELECT " + ATTACHMENT_METADATA + " FROM session_attachments WHERE session_id=? AND id=?",
                    this::attachmentRow, sessionId, reference.id())
                    .orElseThrow(() -> new StoreNotFoundException("Attachment does not exist in the selected session"));
            if (!metadata.sha256().equals(reference.sha256()))
                throw new StoreConflictException("Attachment no longer matches the reviewed SHA-256");
            bytes += metadata.sizeBytes();
            if (bytes > RunImage.MAX_TOTAL_BYTES)
                throw new IllegalArgumentException("Combined images exceed the current 1 MiB input budget");
            var content = readAttachment(sessionId, reference.id());
            images.add(new RunImage(metadata.id(), metadata.name(), metadata.declaredMediaType(), reference.sha256(), content.bytes()));
        }
        return RunImage.reviewedList(images);
    }

    @Override
    public synchronized ManagedRun createImageRun(ManagedRun managed, IdempotencyRequest request,
                                                   List<AttachmentStore.Reference> references) {
        Objects.requireNonNull(managed, "run");
        var refs = AttachmentStore.validateReferences(references);
        if (refs.isEmpty() || managed.previousRunId() != null || !"normal".equals(managed.scenario()))
            throw new IllegalArgumentException("Image submission requires a new normal task with reviewed images");
        return transaction(() -> {
            validateIdempotencyTarget(managed, request, false);
            var existing = idempotentRun(request);
            if (existing.isPresent()) {
                if (!imageReferences(existing.get().run().id()).equals(refs))
                    throw new StoreConflictException("Idempotency-Key is already bound to different images");
                return replayCompatible(existing.get(), managed);
            }
            UUID sessionId = managed.run().sessionId();
            reviewedImages(sessionId, refs);
            insertRun(managed);
            for (int position = 0; position < refs.size(); position++) {
                var reference = refs.get(position);
                update("INSERT INTO run_image_attachments(run_id,session_id,attachment_id,position,sha256) VALUES(?,?,?,?,?)",
                        managed.run().id(), sessionId, reference.id(), position, reference.sha256());
            }
            rememberIdempotency(managed, request);
            return managed;
        });
    }

    private List<AttachmentStore.Reference> imageReferences(UUID runId) throws SQLException {
        return rows("SELECT attachment_id,sha256 FROM run_image_attachments WHERE run_id=? ORDER BY position",
                row -> new AttachmentStore.Reference(UUID.fromString(row.getString(1)), row.getString(2)), runId);
    }

    @Override
    public synchronized List<AttachmentStore.Metadata> runAttachments(UUID runId) {
        return read(() -> {
            ManagedRun managed = requireRun(runId);
            List<AttachmentStore.Metadata> metadata = new ArrayList<>();
            for (var reference : imageReferences(runId)) {
                var item = one("SELECT " + ATTACHMENT_METADATA + " FROM session_attachments WHERE session_id=? AND id=?",
                        this::attachmentRow, managed.run().sessionId(), reference.id())
                        .orElseThrow(() -> new StoreException("A bound attachment is missing"));
                if (!item.sha256().equals(reference.sha256())) throw new StoreException("Bound attachment identity differs");
                metadata.add(item);
            }
            return List.copyOf(metadata);
        });
    }

    @Override
    public synchronized List<RunImage> reviewImages(UUID sessionId, List<AttachmentStore.Reference> references) {
        return read(() -> reviewedImages(sessionId, references));
    }

    @Override
    public synchronized List<RunImage> runImages(UUID runId) {
        return read(() -> reviewedImages(requireRun(runId).run().sessionId(), imageReferences(runId)));
    }

    @Override public synchronized MemoryCatalog projectMemories(UUID projectId, int limit, long offset) {
        return read(() -> harness.catalog(projectId, limit, offset));
    }
    @Override public synchronized MemoryChange createProjectMemory(UUID projectId, long revision, String title, String content, Instant now) {
        return transaction(() -> harness.create(UUID.randomUUID(), projectId, revision, title, content, now));
    }
    @Override public synchronized MemoryChange updateProjectMemory(UUID projectId, UUID memoryId, long revision, String title, String content, Instant now) {
        return transaction(() -> harness.edit(projectId, memoryId, revision, title, content, now));
    }
    @Override public synchronized MemoryChange deleteProjectMemory(UUID projectId, UUID memoryId, long revision, Instant now) {
        return transaction(() -> harness.delete(projectId, memoryId, revision, now));
    }
    @Override public synchronized ContextReview previewHarnessContext(UUID sessionId, String prompt, List<UUID> memoryIds) {
        return read(() -> harness.preview(one("SELECT * FROM sessions WHERE id=?", this::sessionRow, sessionId)
                .orElseThrow(() -> new StoreNotFoundException("Session not found")), prompt, memoryIds));
    }
    @Override public synchronized ContextReview reviewHarnessContext(UUID sessionId, String prompt, List<UUID> memoryIds, long expectedRevision) {
        HarnessMemory.revision(expectedRevision);
        return read(() -> harness.preview(one("SELECT * FROM sessions WHERE id=?", this::sessionRow, sessionId)
                .orElseThrow(() -> new StoreNotFoundException("Session not found")), prompt, memoryIds, expectedRevision));
    }
    @Override public synchronized ManagedRun createHarnessRun(ManagedRun managed, ContextReview context, IdempotencyRequest request) {
        Objects.requireNonNull(managed); Objects.requireNonNull(context); Objects.requireNonNull(request);
        if (!HarnessMemory.IDEMPOTENT_OPERATION.equals(request.operation())
                || !request.targetId().equals(managed.run().sessionId()) || managed.previousRunId() != null
                || !"normal".equals(managed.scenario())) throw new IllegalArgumentException("Invalid reviewed context submission");
        return transaction(() -> {
            var replay = idempotentRun(request);
            if (replay.isPresent()) return replay.get();
            Session owner = one("SELECT * FROM sessions WHERE id=?", this::sessionRow, managed.run().sessionId())
                    .orElseThrow(() -> new StoreNotFoundException("Session not found"));
            if ("remote".equals(owner.runtimeId()) || EngineeringProtocol.RUNTIME_ID.equals(owner.runtimeId()))
                throw new StoreConflictException("Reviewed project memory is limited to independent local sessions");
            harness.verifyReview(owner, context);
            insertRun(managed);
            harness.saveContext(managed, context);
            rememberIdempotency(managed, request);
            return managed;
        });
    }
    @Override public synchronized Optional<ContextReceipt> findHarnessContext(UUID runId) {
        return read(() -> {
            ManagedRun run = requireRun(runId);
            Session owner = one("SELECT * FROM sessions WHERE id=?", this::sessionRow, run.run().sessionId()).orElseThrow();
            return harness.context(run, owner);
        });
    }

    @Override
    public synchronized ManagedRun createRun(ManagedRun managed) {
        return createRun(managed, null);
    }

    @Override
    public synchronized ManagedRun createRun(ManagedRun managed, IdempotencyRequest idempotency) {
        Objects.requireNonNull(managed, "run");
        return transaction(() -> {
            validateIdempotencyTarget(managed, idempotency, false);
            Optional<ManagedRun> existing = idempotentRun(idempotency);
            if (existing.isPresent()) return replayCompatible(existing.get(), managed);
            insertRun(managed);
            rememberIdempotency(managed, idempotency);
            return managed;
        });
    }

    @Override
    public synchronized Optional<ManagedRun> findIdempotentRun(IdempotencyRequest idempotency) {
        return read(() -> idempotentRun(idempotency));
    }

    @Override
    public synchronized boolean hasUnfinishedRuntime(String runtimeId) {
        return read(() -> scalarLong("SELECT COUNT(*) FROM runs r JOIN sessions s ON s.id=r.session_id "
                + "WHERE s.runtime_id=? AND (r.state NOT IN ('SUCCEEDED','FAILED','CANCELED') "
                + "OR EXISTS (SELECT 1 FROM workspace_execution_guards g WHERE g.run_id=r.id))", runtimeId) > 0);
    }

    @Override
    public synchronized ManagedRun createFollowUpRun(Session target, ManagedRun child, String contextSha256, String userPrompt,
                                                     IdempotencyRequest idempotency) {
        Objects.requireNonNull(target); Objects.requireNonNull(child);
        if (contextSha256 == null || !contextSha256.matches("[a-f0-9]{64}") || child.previousRunId() == null
                || userPrompt == null || userPrompt.isBlank() || userPrompt.length() > 16384
                || !target.id().equals(child.run().sessionId()) || !"normal".equals(child.scenario())
                || (idempotency != null && (!idempotency.operation().equals("follow-up")
                    || !idempotency.targetId().equals(child.previousRunId()))))
            throw new IllegalArgumentException("Invalid reviewed conversation follow-up");
        return transaction(() -> {
            var existing = idempotentRun(idempotency);
            if (existing.isPresent()) return existing.get();
            ManagedRun source = requireRun(child.previousRunId());
            Session original = one("SELECT * FROM sessions WHERE id=?", this::sessionRow, source.run().sessionId()).orElseThrow();
            if (source.run().state() != RunState.SUCCEEDED || source.cancellationRequestedAt() != null
                    || pendingOperationInternal(source.run().id()).isPresent()
                    || !original.projectId().equals(target.projectId()) || original.id().equals(target.id())
                    || EngineeringProtocol.RUNTIME_ID.equals(original.runtimeId()) || "remote".equals(original.runtimeId())
                    || EngineeringProtocol.RUNTIME_ID.equals(target.runtimeId()) || "remote".equals(target.runtimeId())
                    || scalarLong("SELECT COUNT(*) FROM workflow_attempts WHERE run_id=?", source.run().id()) != 0)
                throw new StoreConflictException("Only a completed independent local conversation can be followed up in a new session");
            Project project = one("SELECT * FROM projects WHERE id=?", this::projectRow, target.projectId()).orElseThrow();
            Path requested = one("SELECT workspace FROM workspace_authorizations WHERE project_id=? AND authorized=1",
                    row -> Path.of(row.getString(1)), target.projectId()).orElse(project.workspace());
            for (WorkspaceExecutionGuard guard : rows("SELECT * FROM workspace_execution_guards", this::guardRow)) {
                Path owned = Path.of(guard.workspace());
                if (target.projectId().equals(guard.projectId()) || requested.startsWith(owned) || owned.startsWith(requested))
                    throw new StoreConflictException("Finish active work and reconcile retained workspace guards before following up");
            }
            if (scalarLong("SELECT COUNT(*) FROM runs r JOIN sessions s ON s.id=r.session_id WHERE s.project_id=? "
                    + "AND r.state NOT IN ('SUCCEEDED','FAILED','CANCELED')", target.projectId()) != 0)
                throw new StoreConflictException("Finish or retire existing work before following up this conversation");
            requireManagedWorktreeReady(target.projectId());
            update("INSERT INTO sessions(id,project_id,runtime_id,created_at) VALUES(?,?,?,?)",
                    target.id(), target.projectId(), target.runtimeId(), target.createdAt());
            insertRun(child, false, false, true);
            update("INSERT INTO run_followups(child_run_id,source_run_id,context_sha256,user_prompt,created_at) VALUES(?,?,?,?,?)",
                    child.run().id(), source.run().id(), contextSha256, userPrompt, child.run().createdAt());
            rememberIdempotency(child, idempotency);
            return child;
        });
    }

    @Override
    public synchronized Optional<RunFollowUp> findFollowUp(UUID runId) {
        return read(() -> {
            requireRun(runId);
            return one("SELECT * FROM run_followups WHERE child_run_id=?", row -> new RunFollowUp(
                    UUID.fromString(row.getString("child_run_id")), UUID.fromString(row.getString("source_run_id")),
                    row.getString("context_sha256"), row.getString("user_prompt"), Instant.parse(row.getString("created_at"))), runId);
        });
    }

    private Optional<ManagedRun> idempotentRun(IdempotencyRequest request) throws SQLException {
        if (request == null) return Optional.empty();
        return one("SELECT fingerprint,run_id FROM run_idempotency WHERE operation=? AND target_id=? AND request_key=?", row -> {
            if (!request.fingerprint().equals(row.getString("fingerprint"))) {
                throw new StoreConflictException("Idempotency-Key is already bound to different request contents");
            }
            return requireRun(UUID.fromString(row.getString("run_id")));
        }, request.operation(), request.targetId(), request.key());
    }

    private void rememberIdempotency(ManagedRun managed, IdempotencyRequest request) throws SQLException {
        if (request != null) update("INSERT INTO run_idempotency(operation,target_id,request_key,fingerprint,run_id,created_at) "
                        + "VALUES(?,?,?,?,?,?)", request.operation(), request.targetId(), request.key(), request.fingerprint(),
                managed.run().id(), managed.run().createdAt());
    }

    private static void validateIdempotencyTarget(ManagedRun managed, IdempotencyRequest request, boolean resume) {
        if (request == null) return;
        String operation = resume ? "resume" : managed.previousRunId() == null ? "start" : "retry";
        UUID target = managed.previousRunId() == null ? managed.run().sessionId() : managed.previousRunId();
        if (!request.operation().equals(operation) || !request.targetId().equals(target)) {
            throw new IllegalArgumentException("Idempotency action/target does not match the new attempt");
        }
    }

    private static ManagedRun replayCompatible(ManagedRun existing, ManagedRun candidate) {
        if (!existing.run().sessionId().equals(candidate.run().sessionId())
                || !existing.prompt().equals(candidate.prompt()) || !existing.scenario().equals(candidate.scenario())
                || !Objects.equals(existing.previousRunId(), candidate.previousRunId())) {
            throw new StoreConflictException("Idempotency-Key is already bound to a different attempt input");
        }
        return existing;
    }

    private void insertRun(ManagedRun managed) throws SQLException {
        insertRun(managed, false);
    }

    private void insertRun(ManagedRun managed, boolean graphCreation) throws SQLException {
        insertRun(managed, graphCreation, false);
    }

    private void insertRun(ManagedRun managed, boolean graphCreation, boolean engineeringCreation) throws SQLException {
        insertRun(managed, graphCreation, engineeringCreation, false);
    }

    private void insertRun(ManagedRun managed, boolean graphCreation, boolean engineeringCreation, boolean followUp) throws SQLException {
        Run run = managed.run();
        if (run.state() != RunState.QUEUED || managed.cancellationRequestedAt() != null) {
            throw new StoreConflictException("A new attempt must be queued");
        }
        Session owner = one("SELECT * FROM sessions WHERE id=?", this::sessionRow, run.sessionId())
                .orElseThrow(() -> new StoreNotFoundException("Session does not exist"));
        if (EngineeringProtocol.RUNTIME_ID.equals(owner.runtimeId()) != engineeringCreation) {
            throw new StoreConflictException("Engineering attempts require their immutable plan and cannot use generic start, retry, resume or graph submission");
        }
        Project ownedProject = one("SELECT * FROM projects WHERE id=?", this::projectRow, owner.projectId()).orElseThrow();
        Path ownedPath = one("SELECT workspace FROM workspace_authorizations WHERE project_id=?", row -> Path.of(row.getString(1)),
                owner.projectId()).orElse(ownedProject.workspace());
        if (reservedByTerminal(ownedPath)) throw new StoreConflictException("A manual terminal reserves this workspace");
        if (reservedByIntegration(ownedPath, null)) throw new StoreConflictException("An unresolved workflow integration reserves this workspace");
        if (!graphCreation && (scalarLong("SELECT COUNT(*) FROM workflow_attempts WHERE session_id=?", owner.id()) != 0
                || activeWorkflow(owner.projectId()))) {
            throw new StoreConflictException("Workflow sessions and active workflow workspaces cannot start independent attempts");
        }
        if (!graphCreation) {
            Project project = one("SELECT * FROM projects WHERE id=?", this::projectRow, owner.projectId()).orElseThrow();
            Path requested = one("SELECT workspace FROM workspace_authorizations WHERE project_id=? AND authorized=1",
                    row -> Path.of(row.getString(1)), owner.projectId()).orElse(project.workspace());
            if (reservedByWorkflow(requested, null)) throw new StoreConflictException("An active workflow reserves this workspace, even through another project alias");
        }
        requireManagedWorktreeReady(owner.projectId());
        teams.admit(managed, owner);
        if (managed.previousRunId() != null) {
            ManagedRun previous = requireRun(managed.previousRunId());
            if (scalarLong("SELECT COUNT(*) FROM workflow_attempts WHERE run_id=?", managed.previousRunId()) != 0) {
                throw new StoreConflictException("Workflow attempts cannot be retried or resumed outside their graph; inspect and cancel the graph before creating a new one");
            }
            if (!previous.run().sessionId().equals(run.sessionId()) && !followUp) {
                throw new StoreConflictException("A linked attempt must belong to the previous attempt's session");
            }
        }
        update("INSERT INTO runs(id,session_id,prompt,scenario,previous_run_id,state,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?)",
                run.id(), run.sessionId(), managed.prompt(), managed.scenario(), managed.previousRunId(),
                run.state(), run.createdAt(), run.updatedAt());
        teams.recordAdmission(managed, owner);
        if (managed.previousRunId() != null) {
            harness.copyContext(requireRun(managed.previousRunId()), managed);
            // A cross-session reviewed text follow-up does not implicitly transfer image bytes.
            if (!followUp) update("INSERT INTO run_image_attachments(run_id,session_id,attachment_id,position,sha256) "
                    + "SELECT ?,session_id,attachment_id,position,sha256 FROM run_image_attachments WHERE run_id=?",
                    run.id(), managed.previousRunId());
        }
    }

    @Override
    public synchronized ManagedRun createResumedRun(ManagedRun child, UUID sourceRunId, long expectedRevision,
                                                    String expectedSha256, IdempotencyRequest idempotency) {
        Objects.requireNonNull(child, "child"); Objects.requireNonNull(sourceRunId, "sourceRunId");
        return transaction(() -> {
            validateIdempotencyTarget(child, idempotency, true);
            Optional<ManagedRun> existing = idempotentRun(idempotency);
            if (existing.isPresent()) return replayCompatible(existing.get(), child);
            ManagedRun source = requireRun(sourceRunId);
            if (source.run().state() != RunState.PAUSED || source.cancellationRequestedAt() != null
                    || !sourceRunId.equals(child.previousRunId()) || !source.run().sessionId().equals(child.run().sessionId())
                    || !source.prompt().equals(child.prompt()) || !source.scenario().equals(child.scenario())) {
                throw new StoreConflictException("A continuation requires the matching paused, uncanceled attempt and unchanged inputs");
            }
            if (pendingOperationInternal(sourceRunId).isPresent()) {
                throw new StoreConflictException("Interrupted operation outcome is uncertain; this checkpoint cannot be replayed");
            }
            if (one("SELECT child_run_id FROM run_continuations WHERE source_run_id=?", row -> row.getString(1), sourceRunId).isPresent()) {
                throw new StoreConflictException("This paused attempt already has a continuation");
            }
            RunCheckpoint checkpoint = checkpointInternal(sourceRunId)
                    .orElseThrow(() -> new StoreConflictException("The paused attempt has no durable checkpoint"));
            if (checkpoint.revision() != expectedRevision || !checkpoint.sha256().equals(expectedSha256)) {
                throw new StoreConflictException("The selected checkpoint revision or checksum changed");
            }
            Session owner = one("SELECT * FROM sessions WHERE id=?", this::sessionRow, source.run().sessionId()).orElseThrow();
            Project project = one("SELECT * FROM projects WHERE id=?", this::projectRow, owner.projectId()).orElseThrow();
            if (!owner.runtimeId().equals(checkpoint.runtimeId())) {
                throw new StoreConflictException("Checkpoint runtime does not match its session");
            }
            for (WorkspaceExecutionGuard guard : rows("SELECT * FROM workspace_execution_guards", this::guardRow)) {
                Path requested = project.workspace();
                Path owned = Path.of(guard.workspace());
                if (owner.projectId().equals(guard.projectId()) || requested.startsWith(owned) || owned.startsWith(requested)) {
                    throw new StoreConflictException("Reconcile the interrupted workspace guard before continuing");
                }
            }
            insertRun(child);
            update("INSERT INTO run_continuations(child_run_id,source_run_id,source_revision,source_sha256,created_at) VALUES(?,?,?,?,?)",
                    child.run().id(), sourceRunId, expectedRevision, expectedSha256, child.run().createdAt());
            saveCheckpointInternal(child.run().id(), checkpoint.checkpoint(), child.run().createdAt());
            appendInternal(child.run().id(), UUID.randomUUID(), CONTROL_SOURCE, EventType.RUN_RESUMED,
                    new EventPayload.RunResumed(sourceRunId, expectedRevision, expectedSha256), RunState.QUEUED, RunState.QUEUED,
                    child.run().createdAt());
            rememberIdempotency(child, idempotency);
            return child;
        });
    }

    @Override
    public synchronized Optional<RunCheckpoint> findCheckpoint(UUID runId) {
        return read(() -> { requireRun(runId); return checkpointInternal(runId); });
    }

    @Override
    public synchronized Optional<RunCheckpoint> findResumeCheckpoint(UUID childRunId) {
        return read(() -> {
            requireRun(childRunId);
            return one("SELECT source_run_id,source_revision,source_sha256 FROM run_continuations WHERE child_run_id=?", row -> {
                RunCheckpoint seed = checkpointInternal(UUID.fromString(row.getString("source_run_id")))
                        .orElseThrow(() -> new StoreException("Continuation checkpoint is missing"));
                if (seed.revision() != row.getLong("source_revision") || !seed.sha256().equals(row.getString("source_sha256"))) {
                    throw new StoreException("Continuation checkpoint changed after it was consumed");
                }
                return seed;
            }, childRunId);
        });
    }

    @Override
    public synchronized Optional<UUID> resumedRunId(UUID sourceRunId) {
        return read(() -> {
            requireRun(sourceRunId);
            return one("SELECT child_run_id FROM run_continuations WHERE source_run_id=?",
                    row -> UUID.fromString(row.getString(1)), sourceRunId);
        });
    }

    @Override
    public synchronized Optional<RunOperation> pendingOperation(UUID runId) {
        return read(() -> { requireRun(runId); return pendingOperationInternal(runId); });
    }

    private Optional<RunOperation> pendingOperationInternal(UUID runId) throws SQLException {
        return one("SELECT * FROM runtime_operations WHERE run_id=? AND status='STARTED'", this::operationRow, runId);
    }

    @Override
    public synchronized List<RunOperation> operations(UUID runId) {
        return read(() -> {
            requireRun(runId);
            return rows("SELECT * FROM runtime_operations WHERE run_id=? ORDER BY rowid", this::operationRow, runId);
        });
    }

    @Override
    public synchronized void saveCheckpoint(UUID runId, RuntimeCheckpoint checkpoint, Instant now) {
        transaction(() -> {
            requireJournalRun(runId, now);
            if (pendingOperationInternal(runId).isPresent()) {
                throw new StoreConflictException("Cannot save a safe checkpoint over an unfinished operation");
            }
            saveCheckpointInternal(runId, checkpoint, now);
            return null;
        });
    }

    @Override
    public synchronized void beginOperation(UUID runId, String operationId, String kind, String description, Instant now) {
        RunOperation operation = new RunOperation(runId, operationId, kind, description, RunOperation.Status.STARTED, now, null);
        transaction(() -> {
            requireJournalRun(runId, now);
            if (checkpointInternal(runId).isEmpty()) throw new StoreConflictException("An operation requires its initial durable checkpoint");
            if (checkpointPauseRequestedInternal(runId)) {
                throw new StoreConflictException("Pause was requested; retain the completed checkpoint before another operation");
            }
            if (pendingOperationInternal(runId).isPresent()) throw new StoreConflictException("Another operation is already in flight");
            if (one("WITH RECURSIVE lineage(id) AS (SELECT ? UNION ALL SELECT c.source_run_id FROM run_continuations c "
                    + "JOIN lineage l ON c.child_run_id=l.id) SELECT 1 FROM runtime_operations "
                    + "WHERE operation_id=? AND run_id IN (SELECT id FROM lineage)", row -> true, runId, operationId).isPresent()) {
                throw new StoreConflictException("An operation identity cannot be executed again within a continuation chain");
            }
            update("INSERT INTO runtime_operations(run_id,operation_id,kind,description,status,started_at) VALUES(?,?,?,?,?,?)",
                    runId, operationId, kind, description, operation.status(), now);
            appendInternal(runId, UUID.randomUUID(), CONTROL_SOURCE, EventType.OPERATION_STARTED,
                    new EventPayload.OperationStarted(operationId, kind, description), RunState.RUNNING, RunState.RUNNING, now);
            return null;
        });
    }

    @Override
    public synchronized void completeOperation(UUID runId, String operationId, RuntimeCheckpoint checkpoint, Instant now) {
        transaction(() -> {
            requireJournalRun(runId, now);
            RunOperation pending = pendingOperationInternal(runId)
                    .orElseThrow(() -> new StoreConflictException("No operation is awaiting a committed outcome"));
            if (!pending.operationId().equals(operationId) || now.isBefore(pending.startedAt())) {
                throw new StoreConflictException("Operation completion does not match the current intent");
            }
            update("UPDATE runtime_operations SET status='COMPLETED',completed_at=? WHERE run_id=? AND operation_id=?",
                    now, runId, operationId);
            saveCheckpointInternal(runId, checkpoint, now);
            return null;
        });
    }

    @Override
    public synchronized ManagedRun requestCheckpointPause(UUID runId, Instant now) {
        return transaction(() -> {
            ManagedRun current = requireRun(runId);
            if (checkpointPauseRequestedInternal(runId)) return current;
            if ((current.run().state() != RunState.RUNNING && current.run().state() != RunState.WAITING_APPROVAL)
                    || current.cancellationRequestedAt() != null) {
                throw new StoreConflictException("Checkpoint pause requires an active, uncanceled attempt");
            }
            update("UPDATE runs SET checkpoint_pause_requested_at=? WHERE id=?", now, runId);
            appendInternal(runId, UUID.randomUUID(), CONTROL_SOURCE, EventType.CHECKPOINT_PAUSE_REQUESTED,
                    new EventPayload.CheckpointPauseRequested("Pause requested; finish the current operation and stop at a durable checkpoint."),
                    current.run().state(), current.run().state(), now);
            return requireRun(runId);
        });
    }

    @Override
    public synchronized boolean isCheckpointPauseRequested(UUID runId) {
        return read(() -> { requireRun(runId); return checkpointPauseRequestedInternal(runId); });
    }

    private boolean checkpointPauseRequestedInternal(UUID runId) throws SQLException {
        return scalarLong("SELECT COUNT(*) FROM runs WHERE id=? AND checkpoint_pause_requested_at IS NOT NULL", runId) != 0;
    }

    private void requireJournalRun(UUID runId, Instant now) throws SQLException {
        ManagedRun current = requireRun(runId);
        if (current.run().state() != RunState.RUNNING || current.cancellationRequestedAt() != null
                || now == null || now.isBefore(current.run().updatedAt())) {
            throw new StoreConflictException("Journal writes require a running, uncanceled attempt and monotonic time");
        }
    }

    private Optional<RunCheckpoint> checkpointInternal(UUID runId) throws SQLException {
        return one("SELECT * FROM runtime_checkpoints WHERE run_id=?", this::checkpointRow, runId);
    }

    private void saveCheckpointInternal(UUID runId, RuntimeCheckpoint checkpoint, Instant now) throws SQLException {
        Objects.requireNonNull(checkpoint, "checkpoint");
        ManagedRun current = requireRun(runId);
        Session owner = one("SELECT * FROM sessions WHERE id=?", this::sessionRow, current.run().sessionId()).orElseThrow();
        Optional<RunCheckpoint> previous = checkpointInternal(runId);
        long revision = previous.map(value -> Math.addExact(value.revision(), 1)).orElse(1L);
        String checksum = checksum(checkpoint.content());
        update("INSERT INTO runtime_checkpoints(run_id,revision,runtime_id,format,content,summary,sha256,created_at) VALUES(?,?,?,?,?,?,?,?) "
                        + "ON CONFLICT(run_id) DO UPDATE SET revision=excluded.revision,runtime_id=excluded.runtime_id,format=excluded.format,"
                        + "content=excluded.content,summary=excluded.summary,sha256=excluded.sha256,created_at=excluded.created_at",
                runId, revision, owner.runtimeId(), checkpoint.format(), checkpoint.content(), checkpoint.summary(), checksum, now);
        appendInternal(runId, UUID.randomUUID(), CONTROL_SOURCE, EventType.CHECKPOINT_SAVED,
                new EventPayload.CheckpointSaved(revision, checkpoint.format(), checksum, checkpoint.summary()),
                current.run().state(), current.run().state(), now);
    }

    private static String checksum(String content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("SHA-256 is unavailable", impossible); }
    }

    @Override
    public synchronized Optional<ManagedRun> findRun(UUID id) {
        Objects.requireNonNull(id, "id");
        return read(() -> one("SELECT * FROM runs WHERE id=?", this::runRow, id));
    }

    @Override
    public synchronized List<ManagedRun> listRuns(UUID sessionId, int limit, long offset) {
        validatePage(limit, offset);
        return read(() -> sessionId == null
                ? rows("SELECT * FROM runs ORDER BY rowid LIMIT ? OFFSET ?", this::runRow, limit, offset)
                : rows("SELECT * FROM runs WHERE session_id=? ORDER BY rowid LIMIT ? OFFSET ?", this::runRow, sessionId, limit, offset));
    }

    @Override
    public synchronized List<ManagedRun> queuedRuns(int limit) {
        return queuedRuns(limit, Set.of());
    }

    @Override
    public synchronized List<ManagedRun> queuedRuns(int limit, Set<UUID> blockedProjects) {
        validatePage(limit, 0);
        Objects.requireNonNull(blockedProjects, "blockedProjects");
        Set<UUID> excludedProjects = new java.util.HashSet<>(blockedProjects);
        read(() -> {
            List<Path> reserved = new ArrayList<>(integration.reservations().stream().map(Path::of).toList());
            reserved.addAll(terminalReservations());
            if (reserved.isEmpty()) return null;
            for (Project project : rows("SELECT p.id,p.name,COALESCE(a.workspace,p.workspace) AS workspace,p.created_at FROM projects p "
                    + "LEFT JOIN workspace_authorizations a ON a.project_id=p.id WHERE EXISTS "
                    + "(SELECT 1 FROM sessions s JOIN runs r ON r.session_id=s.id WHERE s.project_id=p.id AND r.state='QUEUED')", this::projectRow)) {
                if (reserved.stream().anyMatch(path -> pathsOverlap(path, project.workspace())))
                    excludedProjects.add(project.id());
            }
            return null;
        });
        String excluded = excludedProjects.isEmpty() ? "" : " AND r.session_id NOT IN (SELECT id FROM sessions WHERE project_id IN ("
                + String.join(",", Collections.nCopies(excludedProjects.size(), "?")) + "))";
        List<Object> parameters = new ArrayList<>(excludedProjects);
        parameters.add(limit);
        return read(() -> rows("""
                SELECT r.* FROM runs r WHERE r.state='QUEUED'
                  AND NOT EXISTS (SELECT 1 FROM workspace_execution_guards g JOIN sessions s ON s.project_id=g.project_id
                    WHERE s.id=r.session_id)
                  AND r.rowid=(SELECT MIN(q.rowid) FROM runs q WHERE q.session_id=r.session_id AND q.state='QUEUED')
                  AND NOT EXISTS (SELECT 1 FROM runs active WHERE active.session_id=r.session_id
                    AND active.state IN ('RUNNING','WAITING_APPROVAL','RECOVERING'))
                """ + WORKFLOW_RUN_ELIGIBLE + TeamSqliteRepository.RUN_ELIGIBLE + excluded + " ORDER BY r.rowid LIMIT ?", this::runRow, parameters.toArray()));
    }

    @Override
    public synchronized void claimRun(UUID runId, String canonicalWorkspace, Instant now) {
        transaction(() -> {
            teams.requireClaim(runId);
            ManagedRun current = requireRun(runId);
            Session owner = one("SELECT * FROM sessions WHERE id=?", this::sessionRow, current.run().sessionId()).orElseThrow();
            Project ownedProject = one("SELECT * FROM projects WHERE id=?", this::projectRow, owner.projectId()).orElseThrow();
            Path ownedPath = canonicalWorkspace == null ? one("SELECT workspace FROM workspace_authorizations WHERE project_id=?",
                    row -> Path.of(row.getString(1)), owner.projectId()).orElse(ownedProject.workspace()) : Path.of(canonicalWorkspace);
            if (reservedByTerminal(ownedPath)) throw new StoreConflictException("A manual terminal reserves this workspace");
            if (reservedByIntegration(ownedPath, null)) throw new StoreConflictException("An unresolved workflow integration reserves this workspace");
            if (EngineeringProtocol.RUNTIME_ID.equals(owner.runtimeId())) engineering.verifyClaim(runId, canonicalWorkspace);
            Optional<WorkflowNode> workflowNode = one("SELECT n.*,r.state AS run_state FROM workflow_nodes n JOIN runs r ON r.id=n.run_id WHERE n.run_id=?",
                    this::workflowNodeRow, runId);
            if (workflowNode.isPresent()) {
                if (scalarLong("SELECT COUNT(*) FROM runs r WHERE r.id=? " + WORKFLOW_RUN_ELIGIBLE, runId) == 0) {
                    throw new StoreConflictException("Workflow dependencies, cancellation, or concurrency changed before dispatch");
                }
                WorkflowNode node = workflowNode.get();
                WorkspaceAuthorization grant = one("SELECT * FROM workspace_authorizations WHERE project_id=?", this::authorizationRow, node.projectId())
                        .orElseThrow(() -> new StoreConflictException("Workflow workspace authorization is missing"));
                if (!grant.authorized() || !grant.workspace().equals(node.workspace())
                        || canonicalWorkspace == null || !canonicalWorkspace.equals(node.workspace())) {
                    throw new StoreConflictException("Workflow workspace authorization or canonical identity changed");
                }
            } else if (activeWorkflow(owner.projectId()) || (canonicalWorkspace != null && reservedByWorkflow(Path.of(canonicalWorkspace), null))) {
                throw new StoreConflictException("An active workflow owns this workspace");
            }
            requireManagedWorktreeReady(owner.projectId());
            if (canonicalWorkspace != null) {
                Session session = one("SELECT * FROM sessions WHERE id=?", this::sessionRow,
                        current.run().sessionId()).orElseThrow();
                WorkspaceAuthorization authorization = one("SELECT * FROM workspace_authorizations WHERE project_id=?",
                        this::authorizationRow, session.projectId())
                        .orElseThrow(() -> new StoreConflictException("Workspace has no execution grant"));
                if (!authorization.authorized() || !authorization.workspace().equals(canonicalWorkspace)) {
                    throw new StoreConflictException("Workspace execution grant changed before dispatch");
                }
                Path requested = Path.of(canonicalWorkspace);
                requireManagedWorkspaceReady(requested);
                for (WorkspaceExecutionGuard guard : rows("SELECT * FROM workspace_execution_guards", this::guardRow)) {
                    Path owned = Path.of(guard.workspace());
                    if (requested.startsWith(owned) || owned.startsWith(requested)) {
                        throw new StoreConflictException("Workspace already has an execution owner or unresolved guard");
                    }
                }
                update("INSERT INTO workspace_execution_guards(project_id,run_id,workspace,acquired_at) VALUES(?,?,?,?)",
                        session.projectId(), runId, canonicalWorkspace, now);
            }
            appendInternal(runId, UUID.randomUUID(), CONTROL_SOURCE, EventType.STATE_CHANGED,
                    new EventPayload.StateChanged(RunState.QUEUED, RunState.RUNNING), RunState.QUEUED, RunState.RUNNING, now);
            return null;
        });
    }

    @Override
    public synchronized RuntimeEvent append(UUID runId, UUID eventId, String source, EventType type,
                                             EventPayload payload, RunState expected, RunState next, Instant now) {
        if (type == EventType.APPROVAL_REQUESTED || type == EventType.APPROVAL_RESOLVED || type == EventType.CANCELLATION_REQUESTED
                || type == EventType.CHECKPOINT_SAVED || type == EventType.OPERATION_STARTED || type == EventType.RUN_RESUMED
                || type == EventType.CHECKPOINT_PAUSE_REQUESTED) {
            throw new StoreConflictException("Control events require their atomic approval, journal or continuation operation");
        }
        if (next == RunState.WAITING_APPROVAL && expected != next) {
            throw new StoreConflictException("Entering approval wait requires an atomic approval request");
        }
        return transaction(() -> appendInternal(runId, eventId, source, type, payload, expected, next, now));
    }

    @Override
    public synchronized Approval requestApproval(UUID runId, UUID approvalId, String description, Instant now) {
        Approval requested = new Approval(approvalId, runId, description, ApprovalStatus.PENDING, now, null);
        return transaction(() -> {
            Optional<Approval> existing = one("SELECT * FROM approvals WHERE id=?", this::approvalRow, approvalId);
            if (existing.isPresent()) {
                Approval old = existing.get();
                if (!old.runId().equals(runId) || !old.description().equals(description)) {
                    throw new StoreConflictException("Approval id is already used for a different request");
                }
                return old;
            }
            ManagedRun current = requireRun(runId);
            if (current.run().state() != RunState.RUNNING || current.cancellationRequestedAt() != null) {
                throw new StoreConflictException("Only a running attempt can request approval");
            }
            update("INSERT INTO approvals(id,run_id,description,status,created_at,resolved_at) VALUES(?,?,?,?,?,NULL)",
                    approvalId, runId, description, ApprovalStatus.PENDING, now);
            appendInternal(runId, UUID.randomUUID(), CONTROL_SOURCE, EventType.APPROVAL_REQUESTED,
                    new EventPayload.ApprovalRequested(approvalId, description), RunState.RUNNING, RunState.WAITING_APPROVAL, now);
            return requested;
        });
    }

    @Override
    public synchronized Approval decideApproval(UUID approvalId, boolean approved, Instant now) {
        Objects.requireNonNull(approvalId, "approvalId");
        Objects.requireNonNull(now, "now");
        ApprovalStatus target = approved ? ApprovalStatus.APPROVED : ApprovalStatus.DENIED;
        return transaction(() -> {
            Approval approval = requireApproval(approvalId);
            if (approval.status() == target) return approval;
            if (approval.status() != ApprovalStatus.PENDING) {
                throw new StoreConflictException("Approval is no longer pending or has a different decision");
            }
            ManagedRun current = requireRun(approval.runId());
            if (current.run().state() != RunState.WAITING_APPROVAL || current.cancellationRequestedAt() != null) {
                throw new StoreConflictException("Approval no longer belongs to a waiting attempt");
            }
            Approval resolved = resolved(approval, target, now);
            update("UPDATE approvals SET status=?,resolved_at=? WHERE id=?", target, now, approvalId);
            appendInternal(approval.runId(), UUID.randomUUID(), CONTROL_SOURCE, EventType.APPROVAL_RESOLVED,
                    new EventPayload.ApprovalResolved(approvalId, target), RunState.WAITING_APPROVAL, RunState.WAITING_APPROVAL, now);
            return resolved;
        });
    }

    @Override
    public synchronized Optional<Approval> findApproval(UUID id) {
        Objects.requireNonNull(id, "id");
        return read(() -> one("SELECT * FROM approvals WHERE id=?", this::approvalRow, id));
    }

    @Override
    public synchronized void resumeAfterApproval(UUID runId, UUID approvalId, Instant now) {
        transaction(() -> {
            ManagedRun current = requireRun(runId);
            Approval approval = requireApproval(approvalId);
            if (!approval.runId().equals(runId) || current.cancellationRequestedAt() != null
                    || (approval.status() != ApprovalStatus.APPROVED && approval.status() != ApprovalStatus.DENIED)) {
                throw new StoreConflictException("Provider continuation requires this attempt's completed decision");
            }
            appendInternal(runId, UUID.randomUUID(), CONTROL_SOURCE, EventType.STATE_CHANGED,
                    new EventPayload.StateChanged(RunState.WAITING_APPROVAL, RunState.RUNNING),
                    RunState.WAITING_APPROVAL, RunState.RUNNING, now, true);
            return null;
        });
    }

    @Override
    public synchronized List<Approval> listApprovals(UUID runId) {
        Objects.requireNonNull(runId, "runId");
        return read(() -> {
            requireRun(runId);
            return rows("SELECT * FROM approvals WHERE run_id=? ORDER BY rowid", this::approvalRow, runId);
        });
    }

    @Override
    public synchronized ManagedRun cancelRun(UUID runId, Instant now) {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(now, "now");
        return transaction(() -> {
            ManagedRun current = requireRun(runId);
            if (current.run().state() == RunState.CANCELED) return current;
            if (current.run().state().isTerminal()) {
                throw new StoreConflictException("A completed attempt cannot be canceled");
            }
            expirePending(current, now);
            appendInternal(runId, UUID.randomUUID(), CONTROL_SOURCE, EventType.RUN_FINISHED,
                    new EventPayload.RunFinished(RunState.CANCELED, "Attempt canceled by the user."),
                    current.run().state(), RunState.CANCELED, now);
            return requireRun(runId);
        });
    }

    @Override
    public synchronized ManagedRun requestCancellation(UUID runId, Instant now) {
        return transaction(() -> {
            ManagedRun current = requireRun(runId);
            if (current.run().state() == RunState.CANCELED || current.cancellationRequestedAt() != null) return current;
            if (current.run().state().isTerminal()) {
                throw new StoreConflictException("A completed attempt cannot be canceled");
            }
            update("UPDATE runs SET cancellation_requested_at=? WHERE id=?", now, runId);
            appendInternal(runId, UUID.randomUUID(), CONTROL_SOURCE, EventType.CANCELLATION_REQUESTED,
                    new EventPayload.CancellationRequested("Cancellation requested; waiting for execution cleanup."),
                    current.run().state(), current.run().state(), now);
            return requireRun(runId);
        });
    }

    @Override
    public synchronized List<ManagedRun> recoverInterrupted(Instant now) {
        Objects.requireNonNull(now, "now");
        return transaction(() -> {
            List<ManagedRun> interrupted = rows("SELECT * FROM runs WHERE state IN ('RUNNING','WAITING_APPROVAL','RECOVERING') ORDER BY rowid",
                    this::runRow);
            List<ManagedRun> recovered = new ArrayList<>();
            for (ManagedRun current : interrupted) {
                expirePending(current, now);
                appendInternal(current.run().id(), UUID.randomUUID(), CONTROL_SOURCE, EventType.STATE_CHANGED,
                        new EventPayload.StateChanged(current.run().state(), RunState.PAUSED),
                        current.run().state(), RunState.PAUSED, now);
                recovered.add(requireRun(current.run().id()));
            }
            return List.copyOf(recovered);
        });
    }

    @Override
    public synchronized ManagedRun pauseRun(UUID runId, String reason, Instant now) {
        return transaction(() -> {
            ManagedRun current = requireRun(runId);
            if (current.run().state() == RunState.PAUSED) return current;
            appendInternal(runId, UUID.randomUUID(), CONTROL_SOURCE, EventType.TEXT_DELTA,
                    new EventPayload.TextDelta(reason), current.run().state(), current.run().state(), now);
            expirePending(current, now);
            appendInternal(runId, UUID.randomUUID(), CONTROL_SOURCE, EventType.STATE_CHANGED,
                    new EventPayload.StateChanged(current.run().state(), RunState.PAUSED),
                    current.run().state(), RunState.PAUSED, now);
            return requireRun(runId);
        });
    }

    @Override
    public synchronized EventPage readEvents(UUID runId, long after, int limit) {
        Objects.requireNonNull(runId, "runId");
        validatePage(limit, after);
        return transaction(() -> {
            ManagedRun current = requireRun(runId);
            long tail = scalarLong("SELECT COALESCE(MAX(sequence),0) FROM events WHERE run_id=?", runId);
            List<RuntimeEvent> events = rows("SELECT * FROM events WHERE run_id=? AND sequence>? ORDER BY sequence LIMIT ?",
                    this::eventRow, runId, after, limit);
            return new EventPage(events, current.run().state().isTerminal(), tail);
        });
    }

    @Override
    public synchronized List<RuntimeEvent> artifactEvents(UUID runId) {
        return read(() -> {
            requireRun(runId);
            return rows("SELECT * FROM events WHERE run_id=? AND type='ARTIFACT' ORDER BY sequence", this::eventRow, runId);
        });
    }

    @Override
    public synchronized Optional<RuntimeEvent> artifactEvent(UUID runId, UUID eventId) {
        return read(() -> one("SELECT * FROM events WHERE run_id=? AND event_id=? AND type='ARTIFACT'",
                this::eventRow, runId, eventId));
    }

    private RuntimeEvent appendInternal(UUID runId, UUID eventId, String source, EventType type,
                                        EventPayload payload, RunState expected, RunState next, Instant now) throws SQLException {
        return appendInternal(runId, eventId, source, type, payload, expected, next, now, false);
    }

    private RuntimeEvent appendInternal(UUID runId, UUID eventId, String source, EventType type,
                                        EventPayload payload, RunState expected, RunState next, Instant now,
                                        boolean providerDecisionContinuation) throws SQLException {
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(next, "next");
        // Validate envelope and type before checking an idempotent repeat.
        new RuntimeEvent(eventId, runId, 1, now, source, 1, type, payload);
        validateTransitionEvent(type, payload, expected, next);
        Optional<StoredEvent> duplicate = one("SELECT * FROM events WHERE event_id=?", row ->
                new StoredEvent(eventRow(row), RunState.valueOf(row.getString("expected_state")),
                        RunState.valueOf(row.getString("next_state"))), eventId);
        if (duplicate.isPresent()) {
            StoredEvent old = duplicate.get();
            if (!old.event().runId().equals(runId) || !old.event().source().equals(source) || old.event().type() != type
                    || !old.event().payload().equals(payload) || old.expected() != expected || old.next() != next) {
                throw new StoreConflictException("Event id is already used for different contents or transition");
            }
            return old.event();
        }
        ManagedRun current = requireRun(runId);
        Run run = current.run();
        if (run.state() != expected || run.state().isTerminal()) {
            throw new StoreConflictException("Attempt state changed or is already terminal");
        }
        if (now.isBefore(run.updatedAt())) {
            throw new StoreConflictException("Event time must not precede the last state update");
        }
        if (expected != next && !expected.canTransitionTo(next)) {
            throw new StoreConflictException("Attempt state transition is invalid");
        }
        if (expected == RunState.QUEUED && next == RunState.RUNNING) {
            teams.requireClaim(runId);
            if (scalarLong("SELECT COUNT(*) FROM runs r WHERE r.id=? " + WORKFLOW_RUN_ELIGIBLE, runId) == 0)
                throw new StoreConflictException("Workflow ownership, dependencies, cancellation or concurrency prevent this claim");
            Session owner = one("SELECT * FROM sessions WHERE id=?", this::sessionRow, run.sessionId()).orElseThrow();
            Project project = one("SELECT * FROM projects WHERE id=?", this::projectRow, owner.projectId()).orElseThrow();
            Path path = one("SELECT workspace FROM workspace_authorizations WHERE project_id=?", row -> Path.of(row.getString(1)),
                    owner.projectId()).orElse(project.workspace());
            if (reservedByIntegration(path, null)) throw new StoreConflictException("An unresolved workflow integration reserves this workspace");
        }
        if (next == RunState.RUNNING && expected != RunState.RUNNING
                && scalarLong("SELECT COUNT(*) FROM runs WHERE session_id=? AND id<>? AND state IN ('RUNNING','WAITING_APPROVAL','RECOVERING')",
                run.sessionId(), runId) != 0) {
            throw new StoreConflictException("Another attempt is already active in this session");
        }
        if (expected == RunState.WAITING_APPROVAL && next == RunState.RUNNING) {
            Optional<Approval> latest = one("SELECT * FROM approvals WHERE run_id=? ORDER BY rowid DESC LIMIT 1",
                    this::approvalRow, runId);
            if (latest.isEmpty() || (latest.get().status() != ApprovalStatus.APPROVED
                    && !(providerDecisionContinuation && latest.get().status() == ApprovalStatus.DENIED))) {
                throw new StoreConflictException("A waiting attempt requires an approved decision before continuing");
            }
        }
        if (next.isTerminal()) {
            if (engineering.executionForRun(runId).isPresent()) engineering.verifyTerminal(runId, next);
            if (source.equals("remote")) remote.verifyTerminal(runId, next);
            expirePending(current, now);
            update("DELETE FROM workspace_execution_guards WHERE run_id=?", runId);
        }
        long sequence = scalarLong("SELECT COALESCE(MAX(sequence),0)+1 FROM events WHERE run_id=?", runId);
        RuntimeEvent event = new RuntimeEvent(eventId, runId, sequence, now, source, 1, type, payload);
        update("UPDATE runs SET state=?,updated_at=? WHERE id=?", next, now, runId);
        update("INSERT INTO events(event_id,run_id,sequence,timestamp,source,schema_version,type,payload,expected_state,next_state) VALUES(?,?,?,?,?,?,?,?,?,?)",
                eventId, runId, sequence, now, source, 1, type, codec.encode(payload), expected, next);
        teams.recordUsage(runId, eventId, payload, now);
        if (next.isTerminal() && source.equals("remote")) remote.publishedTerminal(runId);
        return event;
    }

    private static void validateTransitionEvent(EventType type, EventPayload payload, RunState expected, RunState next) {
        boolean valid = switch (payload) {
            case EventPayload.StateChanged change -> change.previous() == expected && change.current() == next && !next.isTerminal();
            case EventPayload.TextDelta ignored -> expected == next && !expected.isTerminal();
            case EventPayload.RunFinished finished -> finished.state() == next && next.isTerminal() && expected != next;
            case EventPayload.ApprovalRequested ignored -> expected == RunState.RUNNING && next == RunState.WAITING_APPROVAL;
            case EventPayload.ApprovalResolved ignored -> expected == next && !expected.isTerminal();
            case EventPayload.RuntimeStarted ignored -> expected == RunState.RUNNING && next == expected;
            case EventPayload.ToolUpdated ignored -> expected == next && !expected.isTerminal();
            case EventPayload.Artifact ignored -> expected == next && !expected.isTerminal();
            case EventPayload.CancellationRequested ignored -> expected == next && !expected.isTerminal();
            case EventPayload.ModelUsage ignored -> expected == RunState.RUNNING && next == expected;
            case EventPayload.CheckpointSaved ignored -> expected == next && (expected == RunState.RUNNING || expected == RunState.QUEUED);
            case EventPayload.OperationStarted ignored -> expected == RunState.RUNNING && next == expected;
            case EventPayload.RunResumed ignored -> expected == RunState.QUEUED && next == expected;
            case EventPayload.CheckpointPauseRequested ignored -> expected == next
                    && (expected == RunState.RUNNING || expected == RunState.WAITING_APPROVAL);
        };
        if (!valid) throw new StoreConflictException("Event payload does not describe the requested state transition");
    }

    private void expirePending(ManagedRun current, Instant now) throws SQLException {
        for (Approval approval : rows("SELECT * FROM approvals WHERE run_id=? AND status='PENDING' ORDER BY rowid",
                this::approvalRow, current.run().id())) {
            resolved(approval, ApprovalStatus.EXPIRED, now);
            update("UPDATE approvals SET status='EXPIRED',resolved_at=? WHERE id=?", now, approval.id());
            appendInternal(current.run().id(), UUID.randomUUID(), CONTROL_SOURCE, EventType.APPROVAL_RESOLVED,
                    new EventPayload.ApprovalResolved(approval.id(), ApprovalStatus.EXPIRED),
                    current.run().state(), current.run().state(), now);
        }
    }

    private static Approval resolved(Approval approval, ApprovalStatus status, Instant now) {
        if (now.isBefore(approval.createdAt())) {
            throw new StoreConflictException("Approval resolution must not precede its creation");
        }
        return new Approval(approval.id(), approval.runId(), approval.description(), status, approval.createdAt(), now);
    }

    private ManagedRun requireRun(UUID id) throws SQLException {
        return one("SELECT * FROM runs WHERE id=?", this::runRow, id)
                .orElseThrow(() -> new StoreNotFoundException("Attempt does not exist"));
    }

    private Workflow requireWorkflow(UUID id) throws SQLException {
        return one("SELECT * FROM workflows WHERE id=?", this::workflowRow, id)
                .orElseThrow(() -> new StoreNotFoundException("Workflow not found"));
    }

    private Workflow workflowRow(ResultSet row) throws SQLException {
        UUID id = UUID.fromString(row.getString("id"));
        List<WorkflowNode> nodes = rows("SELECT n.*,r.state AS run_state FROM workflow_nodes n JOIN runs r ON r.id=n.run_id "
                + "WHERE n.workflow_id=? ORDER BY n.position", this::workflowNodeRow, id);
        boolean allEnded = nodes.stream().allMatch(node -> node.runState().isTerminal());
        Workflow.State state;
        String problem = null;
        if (row.getString("cancellation_requested_at") != null) {
            state = allEnded ? Workflow.State.CANCELED : Workflow.State.CANCELING;
            if (!allEnded) problem = "Cancellation is durable. Waiting for owned cleanup or explicit reconciliation of paused nodes.";
        } else if (nodes.stream().anyMatch(node -> node.runState() == RunState.PAUSED)) {
            state = Workflow.State.PAUSED;
            problem = "A node is paused with an interrupted or checkpointed outcome. No new nodes will start; inspect and reconcile before canceling this graph.";
        } else if (nodes.stream().anyMatch(node -> node.runState() == RunState.FAILED || node.runState() == RunState.CANCELED)) {
            state = Workflow.State.FAILED;
            problem = "A node failed or was canceled. New dispatch is stopped; inspect the node evidence and cancel outstanding nodes.";
        } else if (allEnded) {
            state = Workflow.State.REVIEW_REQUIRED;
            problem = "All node attempts ended successfully. Changes remain in separate workspaces and require conflict and verification review.";
        } else {
            state = Workflow.State.RUNNING;
        }
        Instant updated = Instant.parse(row.getString("updated_at"));
        for (WorkflowNode node : nodes) {
            Instant time = requireRun(node.runId()).run().updatedAt();
            if (time.isAfter(updated)) updated = time;
        }
        return new Workflow(id, UUID.fromString(row.getString("project_id")), row.getString("name"), row.getInt("max_concurrency"),
                state, nodes, Instant.parse(row.getString("created_at")), updated, problem);
    }

    private WorkflowNode workflowNodeRow(ResultSet row) throws SQLException {
        UUID workflowId = UUID.fromString(row.getString("workflow_id"));
        String key = row.getString("node_key");
        List<String> dependencies = rows("SELECT dependency_key FROM workflow_dependencies WHERE workflow_id=? AND node_key=? ORDER BY position",
                dependency -> dependency.getString(1), workflowId, key);
        return new WorkflowNode(key, UUID.fromString(row.getString("session_id")), UUID.fromString(row.getString("project_id")),
                UUID.fromString(row.getString("run_id")), dependencies, row.getString("workspace"), row.getString("branch"),
                row.getString("base_commit"), RunState.valueOf(row.getString("run_state")), row.getString("runtime_id"));
    }

    private WorkflowEvidence workflowEvidenceRow(ResultSet row) throws SQLException {
        String content = row.getString("content"), sha256 = row.getString("sha256");
        if (!checksum(content).equals(sha256)) throw new StoreException("Stored workflow evidence checksum does not match its content");
        return new WorkflowEvidence(UUID.fromString(row.getString("workflow_id")), content, sha256, Instant.parse(row.getString("created_at")));
    }

    private Approval requireApproval(UUID id) throws SQLException {
        return one("SELECT * FROM approvals WHERE id=?", this::approvalRow, id)
                .orElseThrow(() -> new StoreNotFoundException("Approval does not exist"));
    }

    private Project projectRow(ResultSet row) throws SQLException {
        return new Project(UUID.fromString(row.getString("id")), row.getString("name"),
                Path.of(row.getString("workspace")), Instant.parse(row.getString("created_at")));
    }

    private ManagedWorktree worktreeRow(ResultSet row) throws SQLException {
        return new ManagedWorktree(UUID.fromString(row.getString("id")), UUID.fromString(row.getString("parent_project_id")),
                UUID.fromString(row.getString("project_id")), UUID.fromString(row.getString("session_id")),
                row.getString("workspace"), row.getString("branch"), row.getString("base_commit"), row.getString("common_directory"),
                ManagedWorktree.State.valueOf(row.getString("state")), row.getString("problem"),
                Instant.parse(row.getString("created_at")), Instant.parse(row.getString("updated_at")));
    }

    private Session sessionRow(ResultSet row) throws SQLException {
        return new Session(UUID.fromString(row.getString("id")), UUID.fromString(row.getString("project_id")),
                row.getString("runtime_id"), Instant.parse(row.getString("created_at")));
    }

    private ManagedRun runRow(ResultSet row) throws SQLException {
        Run run = new Run(UUID.fromString(row.getString("id")), UUID.fromString(row.getString("session_id")),
                RunState.valueOf(row.getString("state")), Instant.parse(row.getString("created_at")),
                Instant.parse(row.getString("updated_at")));
        String previous = row.getString("previous_run_id");
        String cancelRequested = row.getString("cancellation_requested_at");
        return new ManagedRun(run, row.getString("prompt"), row.getString("scenario"),
                previous == null ? null : UUID.fromString(previous), cancelRequested == null ? null : Instant.parse(cancelRequested));
    }

    private WorkspaceAuthorization authorizationRow(ResultSet row) throws SQLException {
        return new WorkspaceAuthorization(UUID.fromString(row.getString("project_id")), row.getString("workspace"),
                row.getInt("authorized") == 1, Instant.parse(row.getString("updated_at")));
    }

    private WorkspaceExecutionGuard guardRow(ResultSet row) throws SQLException {
        return new WorkspaceExecutionGuard(UUID.fromString(row.getString("run_id")),
                UUID.fromString(row.getString("project_id")), row.getString("workspace"),
                Instant.parse(row.getString("acquired_at")));
    }

    private Approval approvalRow(ResultSet row) throws SQLException {
        String resolved = row.getString("resolved_at");
        return new Approval(UUID.fromString(row.getString("id")), UUID.fromString(row.getString("run_id")),
                row.getString("description"), ApprovalStatus.valueOf(row.getString("status")),
                Instant.parse(row.getString("created_at")), resolved == null ? null : Instant.parse(resolved));
    }

    private RuntimeEvent eventRow(ResultSet row) throws SQLException {
        if (row.getInt("schema_version") != 1) throw new StoreException("Stored event schema is unsupported");
        EventType type = EventType.valueOf(row.getString("type"));
        return new RuntimeEvent(UUID.fromString(row.getString("event_id")), UUID.fromString(row.getString("run_id")),
                row.getLong("sequence"), Instant.parse(row.getString("timestamp")), row.getString("source"),
                row.getInt("schema_version"), type, codec.decode(type, row.getString("payload")));
    }

    private RunCheckpoint checkpointRow(ResultSet row) throws SQLException {
        RuntimeCheckpoint checkpoint;
        try {
            checkpoint = new RuntimeCheckpoint(row.getString("format"), row.getString("content"), row.getString("summary"));
        } catch (IllegalArgumentException corrupt) {
            throw new StoreException("Stored checkpoint envelope is invalid", corrupt);
        }
        if (!checksum(checkpoint.content()).equals(row.getString("sha256"))) {
            throw new StoreException("Stored checkpoint checksum does not match its content");
        }
        return new RunCheckpoint(UUID.fromString(row.getString("run_id")), row.getLong("revision"), row.getString("runtime_id"),
                checkpoint, row.getString("sha256"), Instant.parse(row.getString("created_at")));
    }

    private RunOperation operationRow(ResultSet row) throws SQLException {
        String completed = row.getString("completed_at");
        return new RunOperation(UUID.fromString(row.getString("run_id")), row.getString("operation_id"), row.getString("kind"),
                row.getString("description"), RunOperation.Status.valueOf(row.getString("status")),
                Instant.parse(row.getString("started_at")), completed == null ? null : Instant.parse(completed));
    }

    private int update(String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = prepare(sql, values)) {
            return statement.executeUpdate();
        }
    }

    private long scalarLong(String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = prepare(sql, values); ResultSet rows = statement.executeQuery()) {
            if (!rows.next()) throw new StoreException("Expected a scalar database result");
            return rows.getLong(1);
        }
    }

    private <T> Optional<T> one(String sql, RowMapper<T> mapper, Object... values) throws SQLException {
        try (PreparedStatement statement = prepare(sql, values); ResultSet rows = statement.executeQuery()) {
            return rows.next() ? Optional.of(mapper.map(rows)) : Optional.empty();
        }
    }

    private <T> List<T> rows(String sql, RowMapper<T> mapper, Object... values) throws SQLException {
        try (PreparedStatement statement = prepare(sql, values); ResultSet rows = statement.executeQuery()) {
            List<T> results = new ArrayList<>();
            while (rows.next()) results.add(mapper.map(rows));
            return List.copyOf(results);
        }
    }

    private PreparedStatement prepare(String sql, Object... values) throws SQLException {
        PreparedStatement statement = connection.prepareStatement(sql);
        try {
            for (int i = 0; i < values.length; i++) {
                Object value = values[i];
                if (value instanceof UUID || value instanceof Instant || value instanceof Path || value instanceof Enum<?>) {
                    statement.setString(i + 1, value.toString());
                } else if (value instanceof byte[] bytes) {
                    statement.setBytes(i + 1, bytes);
                } else {
                    statement.setObject(i + 1, value);
                }
            }
            return statement;
        } catch (SQLException | RuntimeException e) {
            try { statement.close(); } catch (SQLException suppressed) { e.addSuppressed(suppressed); }
            throw e;
        }
    }

    private <T> T read(SqlWork<T> work) {
        ensureOpen();
        try {
            return work.run();
        } catch (SQLException e) {
            throw sqlFailure(e);
        }
    }

    private <T> T transaction(SqlWork<T> work) {
        ensureOpen();
        try {
            connection.setAutoCommit(false);
            try {
                T result = work.run();
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                try { connection.rollback(); } catch (SQLException suppressed) { e.addSuppressed(suppressed); }
                if (e instanceof SQLException sql) throw sqlFailure(sql);
                throw e;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw sqlFailure(e);
        }
    }

    private static StoreException sqlFailure(SQLException error) {
        if ((error.getErrorCode() & 0xff) == 19) {
            return new StoreConflictException("A database uniqueness or relationship constraint was violated", error);
        }
        return new StoreException("Local execution database operation failed", error);
    }

    private static void validatePage(int limit, long offset) {
        if (limit < 1 || limit > 1000 || offset < 0) {
            throw new IllegalArgumentException("Page limit must be 1..1000 and offset must not be negative");
        }
    }

    private void ensureOpen() {
        if (closed) throw new StoreException("Execution store is closed");
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        try {
            connection.close();
        } catch (SQLException e) {
            throw new StoreException("Cannot close the execution database", e);
        } finally {
            lease.close();
        }
    }

    @FunctionalInterface
    private interface SqlWork<T> { T run() throws SQLException; }

    @FunctionalInterface
    private interface RowMapper<T> { T map(ResultSet row) throws SQLException; }

    private record StoredEvent(RuntimeEvent event, RunState expected, RunState next) { }
}
