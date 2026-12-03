package io.execvori.storage;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.execvori.control.WorkflowIntegration;
import io.execvori.control.WorkflowIntegration.Source;
import io.execvori.control.WorkflowIntegration.State;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreException;
import io.execvori.control.store.StoreNotFoundException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Calls are serialized and transacted by the single owning SqliteExecutionStore. */
final class WorkflowIntegrationSqliteRepository {
    private static final DateTimeFormatter TIME = new DateTimeFormatterBuilder().appendInstant(9).toFormatter();
    private final Connection db;
    private final ObjectMapper mapper = new ObjectMapper();

    WorkflowIntegrationSqliteRepository(Connection db) { this.db = db; }

    WorkflowIntegration save(WorkflowIntegration input) throws SQLException {
        if (input.state() != State.PREVIEWED && input.state() != State.CONFLICTED) throw new IllegalArgumentException("A new integration must be a preview");
        if (!input.createdAt().equals(input.updatedAt())) throw new IllegalArgumentException("A new integration cannot already have transitions");
        try (var statement = db.prepareStatement("INSERT INTO workflow_integrations(id,workflow_id,target_project_id,target_workspace,plan_sha256,plan_json,state,created_at,updated_at,problem) VALUES(?,?,?,?,?,?,?,?,?,?)")) {
            bind(statement, input.id(), input.workflowId(), input.targetProjectId(), input.targetWorkspace(), input.sha256(), encode(input),
                    input.state(), input.createdAt(), input.updatedAt(), input.problem());
            statement.executeUpdate();
        }
        return required(input.id());
    }

    Optional<WorkflowIntegration> find(UUID id) throws SQLException {
        try (var statement = db.prepareStatement("SELECT * FROM workflow_integrations WHERE id=?")) {
            bind(statement, id);
            try (var rows = statement.executeQuery()) { return rows.next() ? Optional.of(row(rows)) : Optional.empty(); }
        }
    }

    List<WorkflowIntegration> list(UUID workflowId, int limit, long offset) throws SQLException {
        if (limit < 1 || limit > 1000 || offset < 0) throw new IllegalArgumentException("Invalid integration pagination");
        try (var statement = db.prepareStatement("SELECT * FROM workflow_integrations WHERE workflow_id=? ORDER BY rowid DESC LIMIT ? OFFSET ?")) {
            bind(statement, workflowId, limit, offset); List<WorkflowIntegration> result = new ArrayList<>();
            try (var rows = statement.executeQuery()) { while (rows.next()) result.add(row(rows)); }
            return List.copyOf(result);
        }
    }

    WorkflowIntegration transition(UUID id, State expected, State next, String problem, Instant now) throws SQLException {
        WorkflowIntegration current = required(id);
        if (current.state() != expected) throw new StoreConflictException("The integration state changed; reload its retained receipt");
        boolean allowed = expected == State.PREVIEWED && next == State.APPLYING
                || expected == State.APPLYING && (next == State.APPLIED || next == State.RECOVERY_REQUIRED)
                || expected == State.RECOVERY_REQUIRED && next == State.RETIRED;
        if (!allowed) throw new StoreConflictException("An integration intent cannot be replayed or reset");
        WorkflowIntegration changed = current.withState(next, problem, now);
        try (var statement = db.prepareStatement("UPDATE workflow_integrations SET state=?,updated_at=?,problem=? WHERE id=? AND state=?")) {
            bind(statement, next, now, problem, id, expected);
            if (statement.executeUpdate() != 1) throw new StoreConflictException("The integration state changed");
        }
        return changed;
    }

    void recover(Instant now) throws SQLException {
        try (var statement = db.prepareStatement("UPDATE workflow_integrations SET state='RECOVERY_REQUIRED',updated_at=?,problem=? WHERE state='APPLYING'")) {
            bind(statement, now, "The process stopped with an unresolved target application intent. Inspect the target and owned processes; the operation will not be replayed.");
            statement.executeUpdate();
        }
    }

    List<String> reservations() throws SQLException {
        try (var statement = db.prepareStatement("SELECT target_workspace FROM workflow_integrations WHERE state IN ('APPLYING','RECOVERY_REQUIRED') ORDER BY id")) {
            List<String> result = new ArrayList<>();
            try (var rows = statement.executeQuery()) { while (rows.next()) result.add(rows.getString(1)); }
            return List.copyOf(result);
        }
    }

    private WorkflowIntegration required(UUID id) throws SQLException {
        return find(id).orElseThrow(() -> new StoreNotFoundException("Workflow integration not found"));
    }

    private WorkflowIntegration row(ResultSet row) throws SQLException {
        try {
            Payload plan = mapper.readValue(row.getString("plan_json"), Payload.class);
            return new WorkflowIntegration(UUID.fromString(row.getString("id")), UUID.fromString(row.getString("workflow_id")),
                    UUID.fromString(row.getString("target_project_id")), row.getString("target_workspace"), plan.targetBranch(),
                    plan.baseCommit(), plan.targetHead(), plan.targetSnapshotSha256(), plan.targetConfigurationSha256(), plan.resultHead(),
                    row.getString("plan_sha256"), State.valueOf(row.getString("state")), plan.sources(), plan.changedPaths(), plan.conflicts(),
                    Instant.parse(row.getString("created_at")), Instant.parse(row.getString("updated_at")), row.getString("problem"));
        } catch (JsonProcessingException | IllegalArgumentException invalid) { throw new StoreException("Stored integration plan is invalid", invalid); }
    }

    private String encode(WorkflowIntegration plan) {
        try {
            return mapper.writeValueAsString(new Payload(plan.targetBranch(), plan.baseCommit(), plan.targetHead(), plan.targetSnapshotSha256(),
                    plan.targetConfigurationSha256(), plan.resultHead(), plan.sources(), plan.changedPaths(), plan.conflicts()));
        } catch (JsonProcessingException invalid) { throw new StoreException("Cannot encode integration plan", invalid); }
    }

    private record Payload(String targetBranch, String baseCommit, String targetHead, String targetSnapshotSha256,
                           String targetConfigurationSha256, String resultHead, List<Source> sources,
                           List<String> changedPaths, List<String> conflicts) { }

    private static void bind(PreparedStatement statement, Object... values) throws SQLException {
        for (int index = 0; index < values.length; index++) {
            Object value = values[index];
            if (value instanceof Instant instant) value = TIME.format(instant);
            else if (value instanceof UUID || value instanceof Enum<?>) value = value.toString();
            statement.setObject(index + 1, value);
        }
    }
}
