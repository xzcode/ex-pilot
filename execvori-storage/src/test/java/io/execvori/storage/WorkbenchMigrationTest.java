package io.execvori.storage;

import static org.junit.jupiter.api.Assertions.*;
import io.execvori.control.store.IdempotencyRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkbenchMigrationTest {
    @TempDir Path directory;

    @Test
    void exactSchemaNineUpgradePreservesIdempotentInputsAndCreatesVerifiedPreMigrationSnapshot() throws Exception {
        Path database = directory.resolve("schema-nine.db");
        UUID project = UUID.randomUUID(), session = UUID.randomUUID(), run = UUID.randomUUID();
        String now = Instant.parse("2026-12-02T08:00:00Z").toString();
        var request = IdempotencyRequest.of("start", session, "original-key", "Original user task", "normal");
        List<String> names = List.of("V001__execution_store.sql", "V002__workspace_execution.sql",
                "V003__managed_worktrees.sql", "V004__native_checkpoints.sql", "V005__workflows.sql",
                "V006__remote_workers.sql", "V007__remote_access.sql", "V008__engineering.sql", "V009__team_governance.sql");
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database.toUri()); var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE schema_migrations(version INTEGER PRIMARY KEY,name TEXT NOT NULL,checksum TEXT NOT NULL,applied_at TEXT NOT NULL)");
            int version = 0;
            for (String name : names) {
                byte[] bytes;
                try (var resource = SchemaMigrator.class.getResourceAsStream("/db/migration/" + name)) { bytes = resource.readAllBytes(); }
                for (String sql : new String(bytes, StandardCharsets.UTF_8).split(";")) if (!sql.isBlank()) statement.execute(sql);
                try (var insert = connection.prepareStatement("INSERT INTO schema_migrations VALUES(?,?,?,?)")) {
                    insert.setInt(1, ++version); insert.setString(2, name);
                    insert.setString(3, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
                    insert.setString(4, now); insert.executeUpdate();
                }
            }
            statement.execute("PRAGMA user_version=9");
            try (var insert = connection.prepareStatement("INSERT INTO projects VALUES(?,?,?,?)")) {
                insert.setString(1, project.toString()); insert.setString(2, "Existing work"); insert.setString(3, directory.toString()); insert.setString(4, now); insert.executeUpdate();
            }
            try (var insert = connection.prepareStatement("INSERT INTO sessions VALUES(?,?,?,?)")) {
                insert.setString(1, session.toString()); insert.setString(2, project.toString()); insert.setString(3, "stub"); insert.setString(4, now); insert.executeUpdate();
            }
            try (var insert = connection.prepareStatement("INSERT INTO runs(id,session_id,prompt,scenario,state,created_at,updated_at) VALUES(?,?,?,'normal','SUCCEEDED',?,?)")) {
                insert.setString(1, run.toString()); insert.setString(2, session.toString()); insert.setString(3, "Original user task"); insert.setString(4, now); insert.setString(5, now); insert.executeUpdate();
            }
            try (var insert = connection.prepareStatement("INSERT INTO run_idempotency VALUES('start',?,?,?,?,?)")) {
                insert.setString(1, session.toString()); insert.setString(2, "original-key"); insert.setString(3, request.fingerprint());
                insert.setString(4, run.toString()); insert.setString(5, now); insert.executeUpdate();
            }
        }
        try (var store = new SqliteExecutionStore(database)) {
            assertEquals(10, store.schemaVersion());
            assertEquals(run, store.findIdempotentRun(request).orElseThrow().run().id());
            assertEquals("Original user task", store.findRun(run).orElseThrow().prompt());
            var backup = store.upgradeBackup().orElseThrow();
            assertEquals(9, backup.schemaVersion());
            var snapshot = StorageMaintenance.inspect(Path.of(backup.file()));
            assertEquals(9, snapshot.schemaVersion()); assertTrue(snapshot.recoveryQuarantined());
            assertTrue(store.findFollowUp(run).isEmpty());
        }
        try (var reopened = new SqliteExecutionStore(database)) {
            assertTrue(reopened.upgradeBackup().isEmpty());
            assertEquals(run, reopened.findIdempotentRun(request).orElseThrow().run().id());
        }
    }
}
