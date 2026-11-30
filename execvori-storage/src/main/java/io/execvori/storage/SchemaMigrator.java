package io.execvori.storage;

import io.execvori.control.store.StoreException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HexFormat;

/** Versioned, checksummed migrations; an unfamiliar database is never silently downgraded. */
final class SchemaMigrator {
    private static final int VERSION = 1;
    private static final String NAME = "V001__execution_store.sql";

    private SchemaMigrator() { }

    static void migrate(Connection connection) throws SQLException {
        byte[] migration;
        try (var input = SchemaMigrator.class.getResourceAsStream("/db/migration/" + NAME)) {
            if (input == null) throw new StoreException("Database migration resource is missing");
            migration = input.readAllBytes();
        } catch (IOException e) {
            throw new StoreException("Cannot read database migration", e);
        }
        String checksum;
        try {
            checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(migration));
        } catch (NoSuchAlgorithmException e) {
            throw new StoreException("SHA-256 is unavailable", e);
        }
        int userVersion;
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("PRAGMA user_version")) {
            if (!rows.next()) throw new StoreException("Database schema version is unavailable");
            userVersion = rows.getInt(1);
        }
        if (userVersion > VERSION) throw new StoreException("Database schema is newer than this application");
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
                    if (!rows.next()) throw new StoreException("Database schema inventory is unavailable");
                    if (rows.getLong(1) != 0 || userVersion != 0) {
                        throw new StoreException("Database has no recognized migration history");
                    }
                }
                try (var statement = connection.createStatement()) {
                    statement.executeUpdate("CREATE TABLE schema_migrations (version INTEGER PRIMARY KEY, name TEXT NOT NULL, "
                            + "checksum TEXT NOT NULL, applied_at TEXT NOT NULL)");
                }
            }
            int count = 0;
            try (var statement = connection.createStatement(); var rows = statement.executeQuery(
                    "SELECT version,name,checksum FROM schema_migrations ORDER BY version")) {
                while (rows.next()) {
                    count++;
                    if (rows.getInt("version") != VERSION || !NAME.equals(rows.getString("name"))
                            || !checksum.equals(rows.getString("checksum"))) {
                        throw new StoreException("Database migration version or checksum is incompatible");
                    }
                }
            }
            if (count == 0) {
                if (userVersion != 0) throw new StoreException("Database migration history is incomplete");
                try (var statement = connection.createStatement()) {
                    for (String sql : new String(migration, StandardCharsets.UTF_8).split(";")) {
                        if (!sql.isBlank()) statement.executeUpdate(sql);
                    }
                }
                try (var statement = connection.prepareStatement(
                        "INSERT INTO schema_migrations(version,name,checksum,applied_at) VALUES(?,?,?,?)")) {
                    statement.setInt(1, VERSION);
                    statement.setString(2, NAME);
                    statement.setString(3, checksum);
                    statement.setString(4, Instant.now().toString());
                    statement.executeUpdate();
                }
                try (var statement = connection.createStatement()) {
                    statement.execute("PRAGMA user_version=" + VERSION);
                }
            } else if (userVersion != VERSION) {
                throw new StoreException("Database schema version disagrees with migration history");
            }
            connection.commit();
        } catch (SQLException | RuntimeException e) {
            try { connection.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
            throw e;
        } finally {
            connection.setAutoCommit(true);
        }
    }
}
