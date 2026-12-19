package io.execvori.storage;

import io.execvori.control.store.StoreException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/** Immutable, ordered, checksummed migrations. Existing databases advance transactionally. */
final class SchemaMigrator {
    private static final List<String> NAMES = List.of("V001__execution_store.sql", "V002__workspace_execution.sql",
            "V003__managed_worktrees.sql", "V004__native_checkpoints.sql", "V005__workflows.sql", "V006__remote_workers.sql",
            "V007__remote_access.sql", "V008__engineering.sql", "V009__team_governance.sql", "V010__workbench_followups.sql",
            "V011__harness_project_memory.sql", "V012__workflow_collaboration.sql",
            "V013__session_attachments.sql", "V014__run_image_attachments.sql", "V015__remote_task_creation.sql");

    private SchemaMigrator() { }

    static int currentVersion() { return NAMES.size(); }

    /** Read-only compatibility preflight, before changing journal mode or beginning a migration. */
    static int inspect(Connection connection) throws SQLException {
        int version;
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("PRAGMA user_version")) {
            if (!rows.next()) throw new StoreException("Database schema version is unavailable");
            version = rows.getInt(1);
        }
        if (version > currentVersion()) throw new StoreException("Database schema is newer than this application");
        if (version < 0) throw new StoreException("Database schema version is incompatible");
        int applied = inspectHistory(connection, false);
        if (applied != version) throw new StoreException("Database schema version disagrees with migration history");
        return version;
    }

    /** Snapshots have a deliberately unbootable header; their immutable migration rows stay unchanged. */
    static int inspectSnapshotHistory(Connection connection) throws SQLException {
        return inspectHistory(connection, true);
    }

    private static int inspectHistory(Connection connection, boolean requireHistory) throws SQLException {
        boolean historyExists;
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name='schema_migrations'")) {
            historyExists = rows.next();
        }
        if (!historyExists) {
            try (var statement = connection.createStatement(); var rows = statement.executeQuery(
                    "SELECT COUNT(*) FROM sqlite_master WHERE name NOT LIKE 'sqlite_%'")) {
                if (requireHistory || !rows.next() || rows.getLong(1) != 0) {
                    throw new StoreException("Database has no recognized migration history");
                }
            }
            return 0;
        }
        int applied = 0;
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(
                "SELECT version,name,checksum FROM schema_migrations ORDER BY version")) {
            while (rows.next()) {
                if (applied >= NAMES.size() || rows.getInt("version") != applied + 1) {
                    throw new StoreException("Database migration history is incompatible");
                }
                Migration expected = load(NAMES.get(applied++));
                if (!expected.name().equals(rows.getString("name"))
                        || !expected.checksum().equals(rows.getString("checksum"))) {
                    throw new StoreException("Database migration version or checksum is incompatible");
                }
            }
        }
        if (requireHistory && applied == 0) throw new StoreException("Snapshot migration history is empty");
        return applied;
    }

    static void migrate(Connection connection) throws SQLException {
        List<Migration> migrations = new ArrayList<>();
        for (String name : NAMES) migrations.add(load(name));
        int version = inspect(connection);
        connection.setAutoCommit(false);
        try {
            boolean historyExists;
            try (var statement = connection.createStatement(); var rows = statement.executeQuery(
                    "SELECT 1 FROM sqlite_master WHERE type='table' AND name='schema_migrations'")) {
                historyExists = rows.next();
            }
            if (!historyExists) {
                try (var statement = connection.createStatement(); var rows = statement.executeQuery(
                        "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'")) {
                    if (!rows.next() || rows.getLong(1) != 0 || version != 0) {
                        throw new StoreException("Database has no recognized migration history");
                    }
                }
                try (var statement = connection.createStatement()) {
                    statement.executeUpdate("CREATE TABLE schema_migrations (version INTEGER PRIMARY KEY, name TEXT NOT NULL, "
                            + "checksum TEXT NOT NULL, applied_at TEXT NOT NULL)");
                }
            }
            int applied = inspectHistory(connection, false);
            if (applied != version) throw new StoreException("Database schema version disagrees with migration history");
            for (int index = applied; index < migrations.size(); index++) {
                Migration migration = migrations.get(index);
                try (var statement = connection.createStatement()) {
                    for (String sql : migration.sql().split(";")) {
                        if (!sql.isBlank()) statement.executeUpdate(sql);
                    }
                }
                try (var statement = connection.prepareStatement(
                        "INSERT INTO schema_migrations(version,name,checksum,applied_at) VALUES(?,?,?,?)")) {
                    statement.setInt(1, index + 1);
                    statement.setString(2, migration.name());
                    statement.setString(3, migration.checksum());
                    statement.setString(4, Instant.now().toString());
                    statement.executeUpdate();
                }
                try (var statement = connection.createStatement()) {
                    statement.execute("PRAGMA user_version=" + (index + 1));
                }
            }
            connection.commit();
        } catch (SQLException | RuntimeException error) {
            try { connection.rollback(); } catch (SQLException rollback) { error.addSuppressed(rollback); }
            throw error;
        } finally {
            connection.setAutoCommit(true);
        }
    }

    private static Migration load(String name) {
        try (var input = SchemaMigrator.class.getResourceAsStream("/db/migration/" + name)) {
            if (input == null) throw new StoreException("Database migration resource is missing");
            byte[] bytes = input.readAllBytes();
            String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            return new Migration(name, new String(bytes, StandardCharsets.UTF_8), checksum);
        } catch (IOException | NoSuchAlgorithmException error) {
            throw new StoreException("Cannot load database migration", error);
        }
    }

    private record Migration(String name, String sql, String checksum) { }
}
