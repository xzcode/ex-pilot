package io.execvori.storage;

import io.execvori.control.store.EventPage;
import io.execvori.control.store.ExecutionStore;
import io.execvori.control.store.IdempotencyRequest;
import io.execvori.control.store.RunCheckpoint;
import io.execvori.control.store.RunOperation;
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
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RuntimeEvent;
import io.execvori.runtime.spi.RuntimeCheckpoint;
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
public final class SqliteExecutionStore implements ExecutionStore {
    private static final String CONTROL_SOURCE = "control";
    private final DatabaseLease lease;
    private final Connection connection;
    private final EventCodec codec = new EventCodec();
    private boolean closed;

    public SqliteExecutionStore(Path dbPath) {
        DatabaseLease acquired = DatabaseLease.acquire(dbPath);
        Connection opened = null;
        try {
            Class.forName("org.sqlite.JDBC");
            opened = DriverManager.getConnection("jdbc:sqlite:" + acquired.database());
            try (var statement = opened.createStatement()) {
                statement.execute("PRAGMA busy_timeout=5000");
                statement.execute("PRAGMA foreign_keys=ON");
                statement.execute("PRAGMA journal_mode=WAL");
                statement.execute("PRAGMA synchronous=FULL");
            }
            SchemaMigrator.migrate(opened);
            lease = acquired;
            connection = opened;
        } catch (SQLException | ClassNotFoundException | RuntimeException e) {
            if (opened != null) {
                try { opened.close(); } catch (SQLException suppressed) { e.addSuppressed(suppressed); }
            }
            try { acquired.close(); } catch (RuntimeException suppressed) { e.addSuppressed(suppressed); }
            if (e instanceof StoreException storeError) throw storeError;
            throw new StoreException("Cannot open the local execution database", e);
        }
    }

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
    public synchronized ManagedWorktree createManagedWorktree(ManagedWorktree worktree, Project project, Session session) {
        Objects.requireNonNull(worktree, "worktree");
        if (worktree.state() != ManagedWorktree.State.CREATING || !worktree.projectId().equals(project.id())
                || !worktree.sessionId().equals(session.id()) || !session.projectId().equals(project.id())
                || !worktree.workspace().equals(project.workspace().toString())) {
            throw new IllegalArgumentException("Managed worktree creation requires matching project/session metadata");
        }
        return transaction(() -> {
            Path requested = Path.of(worktree.workspace());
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
                if (unfinishedRuns(current.projectId()) || one("SELECT * FROM workspace_execution_guards WHERE project_id=?",
                        this::guardRow, current.projectId()).isPresent()) {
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
        Run run = managed.run();
        if (run.state() != RunState.QUEUED || managed.cancellationRequestedAt() != null) {
            throw new StoreConflictException("A new attempt must be queued");
        }
        Session owner = one("SELECT * FROM sessions WHERE id=?", this::sessionRow, run.sessionId())
                .orElseThrow(() -> new StoreNotFoundException("Session does not exist"));
        requireManagedWorktreeReady(owner.projectId());
        if (managed.previousRunId() != null) {
            ManagedRun previous = requireRun(managed.previousRunId());
            if (!previous.run().sessionId().equals(run.sessionId())) {
                throw new StoreConflictException("A linked attempt must belong to the previous attempt's session");
            }
        }
        update("INSERT INTO runs(id,session_id,prompt,scenario,previous_run_id,state,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?)",
                run.id(), run.sessionId(), managed.prompt(), managed.scenario(), managed.previousRunId(),
                run.state(), run.createdAt(), run.updatedAt());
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
        String excluded = blockedProjects.isEmpty() ? "" : " AND r.session_id NOT IN (SELECT id FROM sessions WHERE project_id IN ("
                + String.join(",", Collections.nCopies(blockedProjects.size(), "?")) + "))";
        List<Object> parameters = new ArrayList<>(blockedProjects);
        parameters.add(limit);
        return read(() -> rows("""
                SELECT r.* FROM runs r WHERE r.state='QUEUED'
                  AND NOT EXISTS (SELECT 1 FROM workspace_execution_guards g JOIN sessions s ON s.project_id=g.project_id
                    WHERE s.id=r.session_id)
                  AND r.rowid=(SELECT MIN(q.rowid) FROM runs q WHERE q.session_id=r.session_id AND q.state='QUEUED')
                  AND NOT EXISTS (SELECT 1 FROM runs active WHERE active.session_id=r.session_id
                    AND active.state IN ('RUNNING','WAITING_APPROVAL','RECOVERING'))
                """ + excluded + " ORDER BY r.rowid LIMIT ?", this::runRow, parameters.toArray()));
    }

    @Override
    public synchronized void claimRun(UUID runId, String canonicalWorkspace, Instant now) {
        transaction(() -> {
            ManagedRun current = requireRun(runId);
            Session owner = one("SELECT * FROM sessions WHERE id=?", this::sessionRow, current.run().sessionId()).orElseThrow();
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
            expirePending(current, now);
            update("DELETE FROM workspace_execution_guards WHERE run_id=?", runId);
        }
        long sequence = scalarLong("SELECT COALESCE(MAX(sequence),0)+1 FROM events WHERE run_id=?", runId);
        RuntimeEvent event = new RuntimeEvent(eventId, runId, sequence, now, source, 1, type, payload);
        update("UPDATE runs SET state=?,updated_at=? WHERE id=?", next, now, runId);
        update("INSERT INTO events(event_id,run_id,sequence,timestamp,source,schema_version,type,payload,expected_state,next_state) VALUES(?,?,?,?,?,?,?,?,?,?)",
                eventId, runId, sequence, now, source, 1, type, codec.encode(payload), expected, next);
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
