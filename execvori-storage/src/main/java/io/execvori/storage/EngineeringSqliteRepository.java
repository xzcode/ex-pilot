package io.execvori.storage;

import static io.execvori.control.engineering.EngineeringProtocol.*;

import io.execvori.control.engineering.EngineeringProtocol;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreException;
import io.execvori.control.store.StoreNotFoundException;
import io.execvori.domain.RunState;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** All entry points run under the owning SqliteExecutionStore monitor and transaction. */
final class EngineeringSqliteRepository {
    private static final DateTimeFormatter TIME = new DateTimeFormatterBuilder().appendInstant(9).toFormatter();
    private final Connection db;

    EngineeringSqliteRepository(Connection db) { this.db = db; }

    Optional<Execution> idempotentExecution(UUID project, String key, String fingerprint) throws SQLException {
        key(key, fingerprint);
        if (key == null) return Optional.empty();
        return one("SELECT id,fingerprint FROM engineering_executions WHERE project_id=? AND request_key=?", row -> {
            if (!fingerprint.equals(row.getString("fingerprint"))) throw new StoreConflictException("Idempotency-Key is already bound to different engineering inputs");
            return requiredExecution(uuid(row, "id"));
        }, project, key);
    }

    Execution insertExecution(Execution input, String key, String fingerprint) throws SQLException {
        key(key, fingerprint);
        if (input.runState() != RunState.QUEUED || input.latestReview() != null || input.evidenceSha256() != null) throw new IllegalArgumentException("A new engineering execution must be queued without results");
        if (input.kind() != Kind.PIPELINE) {
            Execution source = acceptedPipeline(input.sourceExecutionId());
            if (!source.projectId().equals(input.projectId()) || !source.latestReview().id().equals(input.sourceReviewId())
                    || !source.resultSourceSha256().equals(input.snapshot().sourceSha256())) {
                throw new StoreConflictException("The reviewed source pipeline or its evidence changed during submission");
            }
        }
        PlanSnapshot plan = input.snapshot();
        update("INSERT INTO engineering_executions(id,project_id,session_id,run_id,profile_id,name,kind,source_execution_id,source_review_id,workspace,configuration_sha256,source_head,source_sha256,plan,plan_sha256,request_key,fingerprint,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                input.id(), input.projectId(), input.sessionId(), input.runId(), input.profileId(), input.name(), input.kind(),
                input.sourceExecutionId(), input.sourceReviewId(), plan.workspace(), plan.configurationSha256(), plan.sourceHead(),
                plan.sourceSha256(), plan.plan(), digest(plan.plan()), key, fingerprint, input.createdAt());
        return requiredExecution(input.id());
    }

    Optional<Execution> execution(UUID id) throws SQLException {
        return one("SELECT e.*,r.state AS run_state FROM engineering_executions e JOIN runs r ON r.id=e.run_id WHERE e.id=?", this::executionRow, id);
    }
    Optional<Execution> executionForRun(UUID id) throws SQLException {
        return one("SELECT e.*,r.state AS run_state FROM engineering_executions e JOIN runs r ON r.id=e.run_id WHERE e.run_id=?", this::executionRow, id);
    }
    List<Execution> executions(UUID project, int limit, long offset) throws SQLException {
        page(limit, offset);
        requireProject(project);
        return rows("SELECT e.*,r.state AS run_state FROM engineering_executions e JOIN runs r ON r.id=e.run_id WHERE e.project_id=? ORDER BY e.rowid DESC LIMIT ? OFFSET ?", this::executionRow, project, limit, offset);
    }
    private Execution requiredExecution(UUID id) throws SQLException { return execution(id).orElseThrow(() -> new StoreNotFoundException("Engineering execution not found")); }

    Execution acceptedPipeline(UUID id) throws SQLException {
        Execution source = requiredExecution(id);
        if (source.kind() != Kind.PIPELINE || source.runState() != RunState.SUCCEEDED || source.latestReview() == null
                || source.latestReview().decision() != ReviewDecision.ACCEPTED || source.evidenceSha256() == null
                || !source.latestReview().evidenceSha256().equals(source.evidenceSha256())
                || !source.latestReview().sourceSha256().equals(source.resultSourceSha256())) {
            throw new StoreConflictException("Select a successful pipeline with an explicit acceptance of its exact retained evidence");
        }
        return source;
    }

    void verifyClaim(UUID runId, String workspace) throws SQLException {
        Execution current = executionForRun(runId).orElseThrow(() -> new StoreConflictException("Engineering run has no immutable execution plan"));
        if (!current.snapshot().workspace().equals(workspace)) throw new StoreConflictException("Engineering workspace changed before claim");
        if (current.kind() != Kind.PIPELINE) {
            Execution source = acceptedPipeline(current.sourceExecutionId());
            if (!source.latestReview().id().equals(current.sourceReviewId())) throw new StoreConflictException("Source pipeline acceptance changed before dispatch");
        }
    }

    void verifyTerminal(UUID runId, RunState next) throws SQLException {
        Execution current = executionForRun(runId).orElseThrow();
        if (exists("SELECT 1 FROM runtime_operations WHERE run_id=? AND status='STARTED'", runId)) {
            if (next != RunState.CANCELED || !exists("SELECT 1 FROM engineering_reconciliations WHERE run_id=?", runId)
                    || exists("SELECT 1 FROM workspace_execution_guards WHERE run_id=?", runId)) {
                throw new StoreConflictException("An unresolved engineering operation must remain paused with its guard until explicit target reconciliation");
            }
        }
        if (next == RunState.SUCCEEDED && evidence(current.id()).isEmpty()) throw new StoreConflictException("Engineering success requires committed final evidence");
    }

    Evidence saveEvidence(Evidence evidence) throws SQLException {
        Execution execution = requiredExecution(evidence.executionId());
        if (!digest(evidence.content()).equals(evidence.sha256())) throw new IllegalArgumentException("Engineering evidence checksum does not match content");
        Optional<Evidence> existing = evidence(evidence.executionId());
        if (existing.isPresent()) {
            if (!existing.get().equals(evidence)) throw new StoreConflictException("Final engineering evidence is immutable");
            return existing.get();
        }
        if (execution.runState() != RunState.RUNNING || exists("SELECT 1 FROM runtime_operations WHERE run_id=? AND status='STARTED'", execution.runId())) {
            throw new StoreConflictException("Engineering evidence requires a running attempt with no unresolved operation");
        }
        if (evidence.createdAt().isBefore(execution.createdAt())) throw new IllegalArgumentException("Evidence predates the execution");
        update("INSERT INTO engineering_evidence(execution_id,sha256,source_sha256,content,created_at) VALUES(?,?,?,?,?)",
                evidence.executionId(), evidence.sha256(), evidence.sourceSha256(), evidence.content(), evidence.createdAt());
        return evidence;
    }
    Optional<Evidence> evidence(UUID id) throws SQLException {
        return one("SELECT * FROM engineering_evidence WHERE execution_id=?", row -> {
            Evidence result = new Evidence(uuid(row, "execution_id"), row.getString("sha256"), row.getString("source_sha256"), row.getString("content"), instant(row, "created_at"));
            if (!digest(result.content()).equals(result.sha256())) throw new StoreException("Stored engineering evidence checksum does not match content");
            return result;
        }, id);
    }

    Review review(UUID id, ReviewDecision decision, long expectedRevision, String evidenceSha256, String notes, Instant now) throws SQLException {
        Execution current = requiredExecution(id);
        long revision = current.latestReview() == null ? 0 : current.latestReview().revision();
        if (expectedRevision < 0 || expectedRevision != revision) throw new StoreConflictException("Engineering review revision changed; inspect the retained decision history");
        if (current.runState() != RunState.SUCCEEDED || current.evidenceSha256() == null
                || !current.evidenceSha256().equals(evidenceSha256)
                || exists("SELECT 1 FROM runtime_operations WHERE run_id=? AND status='STARTED'", current.runId())) {
            throw new StoreConflictException("Only a successful, fully observed execution can receive review against its exact retained evidence");
        }
        Review result = new Review(UUID.randomUUID(), id, revision + 1, decision, evidenceSha256, current.resultSourceSha256(), notes, now);
        update("INSERT INTO engineering_reviews(id,execution_id,revision,decision,evidence_sha256,source_sha256,notes,created_at) VALUES(?,?,?,?,?,?,?,?)",
                result.id(), id, result.revision(), decision, evidenceSha256, result.sourceSha256(), notes, now);
        return result;
    }
    List<Review> reviews(UUID id, int limit, long offset) throws SQLException {
        page(limit, offset); requiredExecution(id);
        return rows("SELECT * FROM engineering_reviews WHERE execution_id=? ORDER BY revision DESC LIMIT ? OFFSET ?", this::reviewRow, id, limit, offset);
    }

    Optional<Milestone> idempotentMilestone(UUID project, String key, String fingerprint) throws SQLException {
        key(key, fingerprint);
        if (key == null) return Optional.empty();
        return one("SELECT * FROM engineering_milestones WHERE project_id=? AND request_key=?", row -> {
            if (!fingerprint.equals(row.getString("fingerprint"))) throw new StoreConflictException("Idempotency-Key is already bound to different milestone inputs");
            return milestoneRow(row);
        }, project, key);
    }
    Milestone createMilestone(Milestone input, String key, String fingerprint) throws SQLException {
        Optional<Milestone> prior = idempotentMilestone(input.projectId(), key, fingerprint);
        if (prior.isPresent()) return prior.get();
        requireProject(input.projectId());
        if (input.state() != MilestoneState.OPEN || input.revision() != 0) throw new IllegalArgumentException("A new milestone must be open at revision zero");
        update("INSERT INTO engineering_milestones(id,project_id,name,description,revision,request_key,fingerprint,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?)",
                input.id(), input.projectId(), input.name(), input.description(), 0, key, fingerprint, input.createdAt(), input.updatedAt());
        return input;
    }
    Optional<Milestone> milestone(UUID id) throws SQLException { return one("SELECT * FROM engineering_milestones WHERE id=?", this::milestoneRow, id); }
    private Milestone requiredMilestone(UUID id) throws SQLException { return milestone(id).orElseThrow(() -> new StoreNotFoundException("Engineering milestone not found")); }
    List<Milestone> milestones(UUID project, int limit, long offset) throws SQLException {
        page(limit, offset); requireProject(project);
        return rows("SELECT * FROM engineering_milestones WHERE project_id=? ORDER BY rowid DESC LIMIT ? OFFSET ?", this::milestoneRow, project, limit, offset);
    }
    MilestoneAcceptance acceptMilestone(UUID id, UUID executionId, long expectedRevision, String notes, Instant now) throws SQLException {
        Milestone current = requiredMilestone(id);
        if (expectedRevision != current.revision()) throw new StoreConflictException("Milestone revision changed; inspect its acceptance history");
        Execution source = acceptedPipeline(executionId);
        if (!current.projectId().equals(source.projectId())) throw new StoreConflictException("A milestone can only accept a pipeline from its own project");
        MilestoneAcceptance accepted = new MilestoneAcceptance(UUID.randomUUID(), id, current.revision() + 1, executionId,
                source.latestReview().id(), source.evidenceSha256(), notes, now);
        update("INSERT INTO engineering_milestone_history(id,milestone_id,revision,execution_id,review_id,evidence_sha256,notes,created_at) VALUES(?,?,?,?,?,?,?,?)",
                accepted.id(), id, accepted.revision(), executionId, accepted.reviewId(), accepted.evidenceSha256(), notes, now);
        update("UPDATE engineering_milestones SET revision=?,accepted_execution_id=?,accepted_review_id=?,updated_at=? WHERE id=?",
                accepted.revision(), executionId, accepted.reviewId(), now, id);
        return accepted;
    }
    List<MilestoneAcceptance> history(UUID id, int limit, long offset) throws SQLException {
        page(limit, offset); requiredMilestone(id);
        return rows("SELECT * FROM engineering_milestone_history WHERE milestone_id=? ORDER BY revision DESC LIMIT ? OFFSET ?", row ->
                new MilestoneAcceptance(uuid(row, "id"), uuid(row, "milestone_id"), row.getLong("revision"), uuid(row, "execution_id"),
                        uuid(row, "review_id"), row.getString("evidence_sha256"), row.getString("notes"), instant(row, "created_at")), id, limit, offset);
    }

    Reconciliation reconcile(UUID id, String notes, Instant now) throws SQLException {
        Execution current = requiredExecution(id);
        if (current.runState() != RunState.PAUSED) throw new StoreConflictException("Only a paused engineering execution can be reconciled");
        if (!exists("SELECT 1 FROM workspace_execution_guards WHERE project_id=? AND run_id=?", current.projectId(), current.runId())) {
            throw new StoreConflictException("The matching engineering workspace guard is no longer present; inspect reconciliation history");
        }
        Reconciliation result = new Reconciliation(UUID.randomUUID(), id, current.runId(), notes, now);
        update("INSERT INTO engineering_reconciliations(id,execution_id,run_id,notes,created_at) VALUES(?,?,?,?,?)", result.id(), id, current.runId(), notes, now);
        update("DELETE FROM workspace_execution_guards WHERE project_id=? AND run_id=?", current.projectId(), current.runId());
        return result;
    }
    List<Reconciliation> reconciliations(UUID id, int limit, long offset) throws SQLException {
        page(limit, offset); requiredExecution(id);
        return rows("SELECT * FROM engineering_reconciliations WHERE execution_id=? ORDER BY rowid DESC LIMIT ? OFFSET ?", row ->
                new Reconciliation(uuid(row, "id"), uuid(row, "execution_id"), uuid(row, "run_id"), row.getString("notes"), instant(row, "created_at")), id, limit, offset);
    }

    private Execution executionRow(ResultSet row) throws SQLException {
        UUID id = uuid(row, "id");
        String planText = row.getString("plan");
        if (!digest(planText).equals(row.getString("plan_sha256"))) throw new StoreException("Stored engineering plan checksum does not match content");
        Kind kind = Kind.valueOf(row.getString("kind"));
        PlanSnapshot snapshot = new PlanSnapshot(row.getString("profile_id"), kind, row.getString("workspace"), row.getString("configuration_sha256"),
                row.getString("source_head"), row.getString("source_sha256"), planText);
        Review review = one("SELECT * FROM engineering_reviews WHERE execution_id=? ORDER BY revision DESC LIMIT 1", this::reviewRow, id).orElse(null);
        String[] evidence = one("SELECT sha256,source_sha256 FROM engineering_evidence WHERE execution_id=?", e -> new String[]{e.getString(1), e.getString(2)}, id).orElse(null);
        RunState runState = RunState.valueOf(row.getString("run_state"));
        return new Execution(id, uuid(row, "project_id"), uuid(row, "session_id"), uuid(row, "run_id"), row.getString("profile_id"), row.getString("name"),
                kind, nullableUuid(row, "source_execution_id"), nullableUuid(row, "source_review_id"), snapshot, runState,
                EngineeringProtocol.state(runState, review), evidence == null ? null : evidence[0], evidence == null ? null : evidence[1], review, instant(row, "created_at"));
    }
    private Review reviewRow(ResultSet row) throws SQLException {
        return new Review(uuid(row, "id"), uuid(row, "execution_id"), row.getLong("revision"), ReviewDecision.valueOf(row.getString("decision")),
                row.getString("evidence_sha256"), row.getString("source_sha256"), row.getString("notes"), instant(row, "created_at"));
    }
    private Milestone milestoneRow(ResultSet row) throws SQLException {
        UUID execution = nullableUuid(row, "accepted_execution_id"), review = nullableUuid(row, "accepted_review_id");
        MilestoneState state = MilestoneState.OPEN;
        if (execution != null) {
            Execution latest = requiredExecution(execution);
            state = latest.latestReview() != null && latest.latestReview().id().equals(review)
                    && latest.latestReview().decision() == ReviewDecision.ACCEPTED
                    ? MilestoneState.ACCEPTED : MilestoneState.REVIEW_REQUIRED;
        }
        return new Milestone(uuid(row, "id"), uuid(row, "project_id"), row.getString("name"), row.getString("description"), row.getLong("revision"),
                state, execution, review, instant(row, "created_at"), instant(row, "updated_at"));
    }
    private void requireProject(UUID id) throws SQLException {
        if (!exists("SELECT 1 FROM projects WHERE id=?", Objects.requireNonNull(id))) throw new StoreNotFoundException("Project not found");
    }
    private boolean exists(String sql, Object... args) throws SQLException { return one(sql, row -> true, args).orElse(false); }
    private int update(String sql, Object... args) throws SQLException { try (var statement = prepare(sql, args)) { return statement.executeUpdate(); } }
    private <T> Optional<T> one(String sql, Mapper<T> map, Object... args) throws SQLException {
        try (var statement = prepare(sql, args); var row = statement.executeQuery()) { return row.next() ? Optional.of(map.read(row)) : Optional.empty(); }
    }
    private <T> List<T> rows(String sql, Mapper<T> map, Object... args) throws SQLException {
        try (var statement = prepare(sql, args); var row = statement.executeQuery()) {
            List<T> result = new ArrayList<>(); while (row.next()) result.add(map.read(row)); return List.copyOf(result);
        }
    }
    private PreparedStatement prepare(String sql, Object... args) throws SQLException {
        PreparedStatement statement = db.prepareStatement(sql);
        for (int index = 0; index < args.length; index++) {
            Object value = args[index];
            if (value instanceof Instant at) value = TIME.format(at);
            else if (value instanceof UUID || value instanceof Enum<?>) value = value.toString();
            statement.setObject(index + 1, value);
        }
        return statement;
    }
    private static UUID uuid(ResultSet row, String column) throws SQLException { return UUID.fromString(row.getString(column)); }
    private static UUID nullableUuid(ResultSet row, String column) throws SQLException { String value = row.getString(column); return value == null ? null : UUID.fromString(value); }
    private static Instant instant(ResultSet row, String column) throws SQLException { return Instant.parse(row.getString(column)); }
    private static void page(int limit, long offset) { if (limit < 1 || limit > 1000 || offset < 0) throw new IllegalArgumentException("Invalid engineering page bounds"); }
    private static void key(String key, String fingerprint) {
        sha256(fingerprint);
        if (key != null && !key.matches("[A-Za-z0-9._:-]{1,192}")) throw new IllegalArgumentException("Invalid Idempotency-Key");
    }
    private static String digest(String content) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    @FunctionalInterface private interface Mapper<T> { T read(ResultSet row) throws SQLException; }
}
