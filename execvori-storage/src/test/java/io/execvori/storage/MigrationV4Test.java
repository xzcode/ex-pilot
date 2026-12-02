package io.execvori.storage;

import static org.junit.jupiter.api.Assertions.*;

import io.execvori.domain.RunState;
import io.execvori.runtime.spi.EventType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MigrationV4Test {
    @TempDir Path directory;
    private static final List<String> NAMES = List.of("V001__execution_store.sql", "V002__workspace_execution.sql", "V003__managed_worktrees.sql");
    private static final List<String> CHECKSUMS = List.of(
            "3d91a05db8a0165f1bb76070a5f6dbaf0266faa988ee707c246a02051f9a65e7",
            "2a189fc5d46e95a5cd77c53deeb8df082d2c38286509bc534b1fde78353a56cc",
            "1d9900293673aef4a423a7428404c4518b7ac8a5e52aedd7e6bb2d8036d03ecc");

    @Test
    void populatedM4DatabaseAdvancesWithoutInventingCheckpointsOrChangingCommittedUsageAndGuards() throws Exception {
        Path database = directory.resolve("actual-m4.db");
        UUID project = UUID.randomUUID(), session = UUID.randomUUID(), run = UUID.randomUUID(), usage = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-01T00:00:00Z");
        Class.forName("org.sqlite.JDBC");
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database)) {
            connection.setAutoCommit(false);
            try (var statement = connection.createStatement()) {
                statement.execute("CREATE TABLE schema_migrations (version INTEGER PRIMARY KEY,name TEXT NOT NULL,checksum TEXT NOT NULL,applied_at TEXT NOT NULL)");
                for (int index = 0; index < NAMES.size(); index++) {
                    byte[] content;
                    try (var input = getClass().getResourceAsStream("/db/migration/" + NAMES.get(index))) {
                        assertNotNull(input); content = input.readAllBytes();
                    }
                    assertEquals(CHECKSUMS.get(index), HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content)));
                    for (String sql : new String(content, StandardCharsets.UTF_8).split(";")) {
                        if (!sql.isBlank()) statement.execute(sql);
                    }
                    insert(connection, "INSERT INTO schema_migrations VALUES(?,?,?,?)", index + 1, NAMES.get(index), CHECKSUMS.get(index), now);
                }
                statement.execute("PRAGMA user_version=3");
            }
            insert(connection, "INSERT INTO projects VALUES(?,?,?,?)", project, "M4 project", directory, now);
            insert(connection, "INSERT INTO sessions VALUES(?,?,?,?)", session, project, "native-api", now);
            insert(connection, "INSERT INTO runs(id,session_id,prompt,scenario,previous_run_id,state,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?)",
                    run, session, "Original M4 task — 输入", "normal", null, "RUNNING", now, now);
            insert(connection, "INSERT INTO workspace_authorizations VALUES(?,?,?,?)", project, directory, 1, now);
            insert(connection, "INSERT INTO workspace_execution_guards VALUES(?,?,?,?)", project, run, directory, now);
            insert(connection, "INSERT INTO events VALUES(?,?,?,?,?,?,?,?,?,?)", usage, run, 1, now, "native-api", 1,
                    "MODEL_USAGE", "{\"turn\":1,\"promptTokens\":10,\"completionTokens\":20,\"totalTokens\":30,\"cumulativeTokens\":30}", "RUNNING", "RUNNING");
            connection.commit();
        }
        try (var migrated = new SqliteExecutionStore(database)) {
            assertEquals("Original M4 task — 输入", migrated.findRun(run).orElseThrow().prompt());
            assertEquals(RunState.RUNNING, migrated.findRun(run).orElseThrow().run().state());
            assertEquals(usage, migrated.readEvents(run, 0, 100).events().getFirst().eventId());
            assertEquals(EventType.MODEL_USAGE, migrated.readEvents(run, 0, 100).events().getFirst().type());
            assertEquals(run, migrated.findWorkspaceGuard(project).orElseThrow().runId());
            assertTrue(migrated.findCheckpoint(run).isEmpty());
            assertTrue(migrated.operations(run).isEmpty());
            assertFalse(migrated.isCheckpointPauseRequested(run));
            assertTrue(migrated.findResumeCheckpoint(run).isEmpty());
            migrated.recoverInterrupted(now.plusSeconds(1));
            assertEquals(RunState.PAUSED, migrated.findRun(run).orElseThrow().run().state());
            assertEquals(run, migrated.findWorkspaceGuard(project).orElseThrow().runId());
            assertEquals(usage, migrated.readEvents(run, 0, 100).events().getFirst().eventId());
            assertTrue(migrated.findCheckpoint(run).isEmpty(), "Legacy event history cannot reconstruct an execution checkpoint");
        }
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database); var statement = connection.createStatement();
             var rows = statement.executeQuery("PRAGMA user_version")) {
            assertTrue(rows.next()); assertEquals(10, rows.getInt(1));
        }
    }

    private static void insert(Connection connection, String sql, Object... values) throws Exception {
        try (var statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < values.length; index++) {
                Object value = values[index];
                statement.setObject(index + 1, value instanceof UUID || value instanceof Instant || value instanceof Path ? value.toString() : value);
            }
            statement.executeUpdate();
        }
    }
}
