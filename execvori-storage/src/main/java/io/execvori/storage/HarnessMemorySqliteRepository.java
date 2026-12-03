package io.execvori.storage;

import io.execvori.control.harness.HarnessMemory;
import static io.execvori.control.harness.HarnessMemory.*;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreException;
import io.execvori.control.store.StoreNotFoundException;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.Session;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Uses only the owning store monitor/transaction. It never calls execution or network services. */
final class HarnessMemorySqliteRepository {
    private final Connection db;
    HarnessMemorySqliteRepository(Connection db) { this.db = db; }

    MemoryCatalog catalog(UUID projectId, int limit, long offset) throws SQLException {
        if (limit < 1 || limit > 1000 || offset < 0) throw new IllegalArgumentException("Invalid memory page");
        long revision = revision(projectId);
        List<Memory> entries = rows("SELECT * FROM project_memories WHERE project_id=? ORDER BY rowid DESC LIMIT ? OFFSET ?",
                this::memory, projectId, limit, offset);
        long total = one("SELECT COUNT(*) FROM project_memories WHERE project_id=?", r -> r.getLong(1), projectId).orElseThrow();
        return HarnessMemory.catalog(projectId, revision, entries, total, limit, offset);
    }

    MemoryChange create(UUID id, UUID projectId, long expected, String title, String content, Instant now) throws SQLException {
        title = HarnessMemory.title(title); content = HarnessMemory.content(content);
        long next = checkedNext(projectId, expected);
        update("INSERT INTO project_memories(id,project_id,revision,title,content,created_at,updated_at) VALUES(?,?,?,?,?,?,?)",
                id, projectId, next, title, content, now, now);
        publishRevision(projectId, next, now);
        return new MemoryChange(projectId, next, requiredMemory(projectId, id));
    }

    MemoryChange edit(UUID projectId, UUID id, long expected, String title, String content, Instant now) throws SQLException {
        title = HarnessMemory.title(title); content = HarnessMemory.content(content);
        long next = checkedNext(projectId, expected);
        requiredMemory(projectId, id);
        update("UPDATE project_memories SET revision=?,title=?,content=?,updated_at=? WHERE project_id=? AND id=?",
                next, title, content, now, projectId, id);
        publishRevision(projectId, next, now);
        return new MemoryChange(projectId, next, requiredMemory(projectId, id));
    }

    MemoryChange delete(UUID projectId, UUID id, long expected, Instant now) throws SQLException {
        long next = checkedNext(projectId, expected);
        requiredMemory(projectId, id);
        update("DELETE FROM project_memories WHERE project_id=? AND id=?", projectId, id);
        publishRevision(projectId, next, now);
        return new MemoryChange(projectId, next, null);
    }

    ContextReview preview(Session session, String prompt, List<UUID> ids) throws SQLException {
        return preview(session, prompt, ids, null);
    }
    ContextReview preview(Session session, String prompt, List<UUID> ids, Long expectedRevision) throws SQLException {
        List<UUID> selected = selectedIds(ids);
        long revision = revision(session.projectId());
        if (expectedRevision != null && revision != expectedRevision)
            throw new StoreConflictException("The reviewed project memory revision changed before admission");
        List<Memory> memories = new ArrayList<>();
        for (UUID id : selected) memories.add(requiredMemory(session.projectId(), id));
        return review(session, revision, prompt, memories);
    }

    void verifyReview(Session session, ContextReview expected) throws SQLException {
        ContextReview current = preview(session, expected.prompt(), expected.memories().stream().map(Memory::id).toList(), expected.memoryRevision());
        if (!current.equals(expected)) throw new StoreConflictException("The reviewed project memory changed before run admission");
    }

    void saveContext(ManagedRun run, ContextReview context) throws SQLException {
        if (!run.run().sessionId().equals(context.sessionId()) || !run.prompt().equals(context.composedPrompt()))
            throw new IllegalArgumentException("Run input does not match its reviewed context");
        update("INSERT INTO run_harness_context(run_id,project_id,memory_revision,user_prompt,context_sha256,created_at) VALUES(?,?,?,?,?,?)",
                run.run().id(), context.projectId(), context.memoryRevision(), context.prompt(), context.contextSha256(), run.run().createdAt());
        int ordinal = 0;
        for (Memory memory : context.memories()) {
            update("INSERT INTO run_harness_memories(run_id,memory_id,ordinal,revision,title,content,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?)",
                    run.run().id(), memory.id(), ordinal++, memory.revision(), memory.title(), memory.content(), memory.createdAt(), memory.updatedAt());
        }
    }

    Optional<ContextReceipt> context(ManagedRun run, Session session) throws SQLException {
        Optional<StoredContext> stored = one("SELECT * FROM run_harness_context WHERE run_id=?", r -> new StoredContext(
                uuid(r,"project_id"), r.getLong("memory_revision"), r.getString("user_prompt"),
                r.getString("context_sha256"), instant(r,"created_at")), run.run().id());
        if (stored.isEmpty()) return Optional.empty();
        StoredContext saved = stored.get();
        if (!saved.projectId().equals(session.projectId())) throw new StoreException("Stored context project does not match its session");
        List<Memory> memories = rows("SELECT * FROM run_harness_memories WHERE run_id=? ORDER BY ordinal", r -> new Memory(
                uuid(r,"memory_id"), saved.projectId(), r.getLong("revision"), r.getString("title"), r.getString("content"),
                instant(r,"created_at"), instant(r,"updated_at")), run.run().id());
        ContextReview reviewed = review(session, saved.revision(), saved.prompt(), memories);
        if (!saved.sha256().equals(reviewed.contextSha256()) || !run.prompt().equals(reviewed.composedPrompt()))
            throw new StoreException("Stored context identity does not match the frozen run input");
        return Optional.of(receipt(run.run().id(), reviewed, saved.createdAt()));
    }

    /** Retry and checkpoint continuation copy frozen notes; the current memory catalog is never consulted. */
    void copyContext(ManagedRun previous, ManagedRun child) throws SQLException {
        if (!previous.run().sessionId().equals(child.run().sessionId()) || !previous.prompt().equals(child.prompt())) return;
        update("INSERT INTO run_harness_context(run_id,project_id,memory_revision,user_prompt,context_sha256,created_at) "
                        + "SELECT ?,project_id,memory_revision,user_prompt,context_sha256,? FROM run_harness_context WHERE run_id=?",
                child.run().id(), child.run().createdAt(), previous.run().id());
        update("INSERT INTO run_harness_memories(run_id,memory_id,ordinal,revision,title,content,created_at,updated_at) "
                        + "SELECT ?,memory_id,ordinal,revision,title,content,created_at,updated_at FROM run_harness_memories WHERE run_id=?",
                child.run().id(), previous.run().id());
    }

    private long revision(UUID projectId) throws SQLException {
        if (one("SELECT 1 FROM projects WHERE id=?", r -> r.getInt(1), projectId).isEmpty())
            throw new StoreNotFoundException("Project not found");
        return one("SELECT revision FROM project_memory_state WHERE project_id=?", r -> r.getLong(1), projectId).orElse(0L);
    }
    private long checkedNext(UUID projectId, long expected) throws SQLException {
        HarnessMemory.revision(expected);
        if (revision(projectId) != expected) throw new StoreConflictException("Refresh the changed project memory before editing");
        return Math.addExact(expected, 1);
    }
    private void publishRevision(UUID projectId, long revision, Instant now) throws SQLException {
        update("INSERT INTO project_memory_state(project_id,revision,updated_at) VALUES(?,?,?) "
                + "ON CONFLICT(project_id) DO UPDATE SET revision=excluded.revision,updated_at=excluded.updated_at", projectId, revision, now);
    }
    private Memory requiredMemory(UUID projectId, UUID id) throws SQLException {
        return one("SELECT * FROM project_memories WHERE project_id=? AND id=?", this::memory, projectId, id)
                .orElseThrow(() -> new StoreNotFoundException("Project memory not found"));
    }
    private Memory memory(ResultSet row) throws SQLException {
        return new Memory(uuid(row,"id"), uuid(row,"project_id"), row.getLong("revision"), row.getString("title"),
                row.getString("content"), instant(row,"created_at"), instant(row,"updated_at"));
    }
    private static UUID uuid(ResultSet row, String name) throws SQLException { return UUID.fromString(row.getString(name)); }
    private static Instant instant(ResultSet row, String name) throws SQLException { return Instant.parse(row.getString(name)); }
    private record StoredContext(UUID projectId, long revision, String prompt, String sha256, Instant createdAt) { }
    private interface Row<T> { T read(ResultSet row) throws SQLException; }
    private <T> Optional<T> one(String sql, Row<T> row, Object... args) throws SQLException {
        try (var statement = prepare(sql, args); var values = statement.executeQuery()) {
            return values.next() ? Optional.of(row.read(values)) : Optional.empty();
        }
    }
    private <T> List<T> rows(String sql, Row<T> row, Object... args) throws SQLException {
        try (var statement = prepare(sql, args); var values = statement.executeQuery()) {
            List<T> result = new ArrayList<>(); while (values.next()) result.add(row.read(values)); return List.copyOf(result);
        }
    }
    private int update(String sql, Object... args) throws SQLException {
        try (var statement = prepare(sql, args)) { return statement.executeUpdate(); }
    }
    private PreparedStatement prepare(String sql, Object... args) throws SQLException {
        PreparedStatement statement = db.prepareStatement(sql);
        try {
            for (int i=0; i<args.length; i++) {
                Object value = args[i];
                if (value instanceof UUID || value instanceof Instant) value = value.toString();
                statement.setObject(i+1, value);
            }
            return statement;
        } catch (SQLException failure) { statement.close(); throw failure; }
    }
}
