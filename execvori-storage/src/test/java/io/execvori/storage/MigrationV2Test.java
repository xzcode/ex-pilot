package io.execvori.storage;

import static org.junit.jupiter.api.Assertions.*;

import io.execvori.domain.RunState;
import io.execvori.domain.WorkspaceAuthorization;
import io.execvori.runtime.spi.EventPayload;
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

class MigrationV2Test {
    // Frozen M1 migration bytes: changing V001 must not silently rewrite this historical fixture.
    private static final String V1_CHECKSUM = "3d91a05db8a0165f1bb76070a5f6dbaf0266faa988ee707c246a02051f9a65e7";
    @TempDir Path directory;

    @Test
    void populatedV1DatabaseUpgradesWithoutRewritingInputsIdsOrCommittedEvents() throws Exception {
        Path database = directory.resolve("actual-v1.db");
        UUID project = UUID.randomUUID();
        UUID session = UUID.randomUUID();
        UUID run = UUID.randomUUID();
        UUID started = UUID.randomUUID();
        UUID text = UUID.randomUUID();
        Instant created = Instant.parse("2026-11-30T00:00:00Z");
        String prompt = "Legacy request — 保留输入\nsecond line";
        byte[] migration;
        try (var input = getClass().getResourceAsStream("/db/migration/V001__execution_store.sql")) {
            assertNotNull(input);
            migration = input.readAllBytes();
        }
        assertEquals(V1_CHECKSUM, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(migration)));
        Class.forName("org.sqlite.JDBC");
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database)) {
            connection.setAutoCommit(false);
            try (var statement = connection.createStatement()) {
                statement.executeUpdate("CREATE TABLE schema_migrations (version INTEGER PRIMARY KEY, name TEXT NOT NULL, "
                        + "checksum TEXT NOT NULL, applied_at TEXT NOT NULL)");
                for (String sql : new String(migration, StandardCharsets.UTF_8).split(";")) {
                    if (!sql.isBlank()) statement.executeUpdate(sql);
                }
            }
            insert(connection, "INSERT INTO schema_migrations VALUES(?,?,?,?)", 1, "V001__execution_store.sql", V1_CHECKSUM, created.toString());
            insert(connection, "INSERT INTO projects VALUES(?,?,?,?)", project.toString(), "Legacy project", directory.toString(), created.toString());
            insert(connection, "INSERT INTO sessions VALUES(?,?,?,?)", session.toString(), project.toString(), "stub", created.toString());
            insert(connection, "INSERT INTO runs VALUES(?,?,?,?,?,?,?,?)", run.toString(), session.toString(), prompt,
                    "normal", null, "RUNNING", created.toString(), created.toString());
            insert(connection, "INSERT INTO events VALUES(?,?,?,?,?,?,?,?,?,?)", started.toString(), run.toString(), 1,
                    created.toString(), "control", 1, "STATE_CHANGED", "{\"previous\":\"QUEUED\",\"current\":\"RUNNING\"}", "QUEUED", "RUNNING");
            insert(connection, "INSERT INTO events VALUES(?,?,?,?,?,?,?,?,?,?)", text.toString(), run.toString(), 2,
                    created.toString(), "stub", 1, "TEXT_DELTA", "{\"text\":\"Legacy output — 中文\"}", "RUNNING", "RUNNING");
            try (var statement = connection.createStatement()) {
                statement.execute("PRAGMA user_version=1");
            }
            connection.commit();
        }

        try (var upgraded = new SqliteExecutionStore(database)) {
            var backup = upgraded.upgradeBackup().orElseThrow();
            assertEquals(1, backup.schemaVersion());
            assertEquals(StorageMaintenance.SnapshotKind.BACKUP, backup.kind());
            assertTrue(backup.consistent());
            assertTrue(backup.recoveryQuarantined());
            assertEquals(1, StorageMaintenance.inspect(Path.of(backup.file())).schemaVersion());
            assertThrows(io.execvori.control.store.StoreException.class,
                    () -> new SqliteExecutionStore(Path.of(backup.file())));
            assertEquals(project, upgraded.findProject(project).orElseThrow().id());
            assertEquals(project, upgraded.findSession(session).orElseThrow().projectId());
            var retained = upgraded.findRun(run).orElseThrow();
            assertEquals(session, retained.run().sessionId());
            assertEquals(prompt, retained.prompt());
            assertEquals("normal", retained.scenario());
            assertEquals(RunState.RUNNING, retained.run().state());
            assertNull(retained.cancellationRequestedAt());
            assertTrue(upgraded.findWorkspaceAuthorization(project).isEmpty());
            var events = upgraded.readEvents(run, 0, 100);
            assertEquals(List.of(started, text), events.events().stream().map(event -> event.eventId()).toList());
            assertEquals(List.of(1L, 2L), events.events().stream().map(event -> event.sequence()).toList());
            assertEquals(2, events.lastSequence());
            assertEquals("Legacy output — 中文", ((EventPayload.TextDelta) events.events().getLast().payload()).text());

            upgraded.saveWorkspaceAuthorization(new WorkspaceAuthorization(project, directory.toString(), true, created.plusSeconds(1)));
            assertNotNull(upgraded.requestCancellation(run, created.plusSeconds(2)).cancellationRequestedAt());
            var next = upgraded.readEvents(run, 2, 100);
            assertEquals(3, next.lastSequence());
            assertEquals(EventType.CANCELLATION_REQUESTED, next.events().getFirst().type());
        }
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
             var statement = connection.createStatement()) {
            try (var rows = statement.executeQuery("PRAGMA user_version")) {
                assertTrue(rows.next());
                assertEquals(15, rows.getInt(1));
            }
            try (var rows = statement.executeQuery("SELECT version, checksum FROM schema_migrations ORDER BY version")) {
                assertTrue(rows.next());
                assertEquals(1, rows.getInt(1));
                assertEquals(V1_CHECKSUM, rows.getString(2));
                assertTrue(rows.next());
                assertEquals(2, rows.getInt(1));
                assertTrue(rows.next());
                assertEquals(3, rows.getInt(1));
                assertTrue(rows.next());
                assertEquals(4, rows.getInt(1));
                assertTrue(rows.next());
                assertEquals(5, rows.getInt(1));
                assertTrue(rows.next());
                assertEquals(6, rows.getInt(1));
                assertTrue(rows.next());
                assertEquals(7, rows.getInt(1));
                assertTrue(rows.next());
                assertEquals(8, rows.getInt(1));
                assertTrue(rows.next());
                assertEquals(9, rows.getInt(1));
                assertTrue(rows.next());
                assertEquals(10, rows.getInt(1));
                assertTrue(rows.next());
                assertEquals(11, rows.getInt(1));
                assertTrue(rows.next());
                assertEquals(12, rows.getInt(1));
                assertTrue(rows.next());
                assertEquals(13, rows.getInt(1));
                assertTrue(rows.next());
                assertEquals(14, rows.getInt(1));
                assertTrue(rows.next());
                assertEquals(15, rows.getInt(1));
                assertFalse(rows.next());
            }
        }
        try (var reopened = new SqliteExecutionStore(database)) {
            assertTrue(reopened.upgradeBackup().isEmpty());
            assertEquals(prompt, reopened.findRun(run).orElseThrow().prompt());
            assertNotNull(reopened.findRun(run).orElseThrow().cancellationRequestedAt());
            assertTrue(reopened.findWorkspaceAuthorization(project).orElseThrow().authorized());
            assertEquals(3, reopened.readEvents(run, 0, 100).lastSequence());
        }
    }

    private static void insert(Connection connection, String sql, Object... values) throws Exception {
        try (var statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < values.length; index++) statement.setObject(index + 1, values[index]);
            statement.executeUpdate();
        }
    }
}
