package io.execvori.storage;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreException;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.Project;
import io.execvori.domain.Run;
import io.execvori.domain.Session;
import io.execvori.domain.WorkspaceAuthorization;
import io.execvori.runtime.spi.RuntimeCheckpoint;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.FileSystemException;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.AclEntryType;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.io.TempDir;

class StorageMaintenanceTest {
    @TempDir Path directory;
    private static final Instant NOW = Instant.parse("2026-12-02T00:00:00Z");
    private static final List<String> PRESERVED_TABLES = List.of("schema_migrations", "projects", "sessions", "runs",
            "workspace_execution_guards", "runtime_operations", "runtime_checkpoints", "events", "terminal_leases");

    @Test
    void backupAndRecoveryKeepUnknownEffectsAndHistoryButCannotBootOrReplaceTheirSource() throws Exception {
        Path database = directory.resolve("状态 with spaces.db");
        populateUnknownOperation(database);
        List<List<String>> before = tableRows(database);
        String original = sha256(database);
        Path backup = directory.resolve("备份 with spaces.sqlite");
        var receipt = StorageMaintenance.backup(database, backup);
        assertEquals(15, receipt.schemaVersion());
        assertEquals(StorageMaintenance.SnapshotKind.BACKUP, receipt.kind());
        assertTrue(receipt.consistent());
        assertTrue(receipt.recoveryQuarantined());
        assertEquals(sha256(backup), receipt.sha256());
        assertEquals(Files.size(backup), receipt.bytes());
        assertEquals(before, tableRows(backup));
        assertEquals(original, sha256(database));
        var manifest = new ObjectMapper().readTree(Path.of(receipt.manifest()).toFile());
        assertEquals(receipt.sha256(), manifest.get("sha256").asText());
        assertFalse(Files.readString(Path.of(receipt.manifest())).contains("private historical prompt"));
        if (Files.getFileStore(backup).supportsFileAttributeView("posix")) {
            assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(backup));
            assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(Path.of(receipt.manifest())));
        } else {
            var acl = Files.getFileAttributeView(backup, AclFileAttributeView.class);
            assertNotNull(acl, "Private ACLs must be supported when POSIX permissions are unavailable");
            assertEquals(1, acl.getAcl().size());
            assertEquals(acl.getOwner(), acl.getAcl().getFirst().principal());
            assertEquals(AclEntryType.ALLOW, acl.getAcl().getFirst().type());
        }
        var info = StorageMaintenance.inspect(backup);
        assertEquals(15, info.schemaVersion());
        assertEquals(Integer.MAX_VALUE, info.headerVersion());
        assertTrue(info.recoveryQuarantined());
        assertEquals("ok", info.integrity());
        assertFalse(info.upgradeRequired());
        String backupHash = sha256(backup);
        assertTrue(assertThrows(StoreException.class, () -> new SqliteExecutionStore(backup)).getMessage().contains("quarantined"));
        assertEquals(backupHash, sha256(backup), "Refused startup must not change snapshot bytes or journal mode");

        Path restored = directory.resolve("recovery.sqlite");
        var recovered = StorageMaintenance.restore(backup, receipt.sha256(), restored);
        assertEquals(StorageMaintenance.SnapshotKind.RECOVERY_COPY, recovered.kind());
        assertEquals(sha256(restored), recovered.sha256());
        assertEquals(before, tableRows(restored));
        assertEquals(original, sha256(database));
        assertEquals(backupHash, sha256(backup));
        assertTrue(StorageMaintenance.inspect(restored).recoveryQuarantined());
        assertThrows(StoreException.class, () -> new SqliteExecutionStore(restored));
        assertEquals(recovered.sha256(), sha256(restored));
        try (var source = new SqliteExecutionStore(database)) {
            assertTrue(source.upgradeBackup().isEmpty(), "Same-schema binary upgrades do not create repeated backups");
            assertEquals(1, source.listProjects(10, 0).size());
        }
    }

    @Test
    void refusedRestoreAndDestinationCollisionsNeverReplaceOrInitializeFiles() throws Exception {
        Path database = directory.resolve("source.db");
        populateUnknownOperation(database);
        var backup = StorageMaintenance.backup(database, directory.resolve("backup.sqlite"));
        Path wrong = directory.resolve("wrong.sqlite");
        assertThrows(StoreException.class, () -> StorageMaintenance.restore(Path.of(backup.file()), "0".repeat(64), wrong));
        assertFalse(Files.exists(wrong));
        assertFalse(Files.exists(wrong.resolveSibling(wrong.getFileName() + ".manifest.json")));
        Path existing = directory.resolve("keep-existing.txt");
        Files.writeString(existing, "Keep this unknown file");
        assertThrows(StoreException.class, () -> StorageMaintenance.restore(Path.of(backup.file()), backup.sha256(), existing));
        assertEquals("Keep this unknown file", Files.readString(existing));
        String original = sha256(database);
        assertThrows(StoreException.class, () -> StorageMaintenance.restore(Path.of(backup.file()), backup.sha256(), database));
        assertEquals(original, sha256(database));
        Path sidecar = directory.resolve("sidecar.sqlite");
        Files.writeString(directory.resolve("sidecar.sqlite-wal"), "unknown WAL");
        assertThrows(StoreException.class, () -> StorageMaintenance.restore(Path.of(backup.file()), backup.sha256(), sidecar));
        assertFalse(Files.exists(sidecar));
        assertEquals("unknown WAL", Files.readString(directory.resolve("sidecar.sqlite-wal")));
        Path manifestCollision = directory.resolve("manifest.sqlite");
        Files.writeString(directory.resolve("manifest.sqlite.manifest.json"), "Keep this manifest");
        assertThrows(StoreException.class, () -> StorageMaintenance.backup(database, manifestCollision));
        assertFalse(Files.exists(manifestCollision));
        assertEquals("Keep this manifest", Files.readString(directory.resolve("manifest.sqlite.manifest.json")));
        assertThrows(StoreException.class, () -> StorageMaintenance.restore(database, original, directory.resolve("not-backup.sqlite")));
        assertFalse(Files.exists(directory.resolve("not-backup.sqlite")));
    }

    @Test
    @Timeout(20)
    void activeStoreLeaseBlocksMaintenanceIncludingAnotherProcessAndMissingInspectionCreatesNoDatabase() throws Exception {
        Path missing = directory.resolve("missing/sub/database.db");
        assertThrows(StoreException.class, () -> StorageMaintenance.inspect(missing));
        assertFalse(Files.exists(missing.getParent()));
        Path database = directory.resolve("owned.db");
        try (var ignored = new SqliteExecutionStore(database)) {
            assertThrows(StoreConflictException.class, () -> StorageMaintenance.inspect(database));
            assertThrows(StoreConflictException.class, () -> StorageMaintenance.backup(database, directory.resolve("no.sqlite")));
            Process process = javaProbe(MaintenanceProbe.class, database.toString());
            try {
                assertTrue(process.waitFor(10, TimeUnit.SECONDS));
                assertEquals(3, process.exitValue(), new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
            } finally { process.destroyForcibly(); }
        }
        assertEquals(15, StorageMaintenance.inspect(database).schemaVersion());
    }

    @Test
    void incompatibleSchemaAndAlteredHistoryAreRejectedBeforeJournalOrDataChanges() throws Exception {
        for (String alteration : List.of("PRAGMA user_version=99", "UPDATE schema_migrations SET checksum='altered' WHERE version=1")) {
            Path database = directory.resolve(UUID.randomUUID() + ".db");
            populateUnknownOperation(database);
            try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database); var sql = connection.createStatement()) {
                sql.execute("PRAGMA journal_mode=DELETE");
                sql.execute(alteration);
            }
            String before = sha256(database);
            assertThrows(StoreException.class, () -> new SqliteExecutionStore(database));
            assertEquals(before, sha256(database));
            assertThrows(StoreException.class, () -> StorageMaintenance.backup(database, directory.resolve("refused.sqlite")));
            assertEquals(before, sha256(database));
            assertFalse(Files.exists(directory.resolve("refused.sqlite")));
            assertFalse(Files.exists(database.resolveSibling(database.getFileName() + ".backups")));
        }
    }

    @Test
    void failedMigrationRollsBackAndRetainsVerifiedPreUpgradeSnapshot() throws Exception {
        Path database = directory.resolve("legacy.db");
        createLegacy(database);
        // A real SQL migration failure after compatibility preflight, not an injected mock exception.
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database); var sql = connection.createStatement()) {
            sql.execute("CREATE TABLE workspace_authorizations (fixture TEXT)");
        }
        String original = sha256(database);
        assertThrows(StoreException.class, () -> new SqliteExecutionStore(database));
        assertEquals(original, sha256(database));
        assertEquals(1, StorageMaintenance.inspect(database).schemaVersion());
        Path backupDirectory = database.resolveSibling(database.getFileName() + ".backups");
        List<Path> backups;
        try (var files = Files.list(backupDirectory)) { backups = files.filter(p -> p.toString().endsWith(".sqlite")).toList(); }
        assertEquals(1, backups.size());
        assertEquals(1, StorageMaintenance.inspect(backups.getFirst()).schemaVersion());
        var manifest = new ObjectMapper().readTree(Path.of(backups.getFirst() + ".manifest.json").toFile());
        assertEquals(sha256(backups.getFirst()), manifest.get("sha256").asText());
        assertEquals("Legacy retained", scalar(backups.getFirst(), "SELECT name FROM projects"));
        assertEquals("1", scalar(backups.getFirst(), "SELECT COUNT(*) FROM schema_migrations"));
    }

    @Test
    @Timeout(20)
    void backupIncludesCommittedWalFramesLeftByAStoppedProcess() throws Exception {
        Path database = directory.resolve("crashed-wal.db");
        try (var ignored = new SqliteExecutionStore(database)) { }
        Process process = javaProbe(WalCrashWriter.class, database.toString(), directory.toString());
        try {
            assertTrue(process.waitFor(10, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue(), new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
        } finally { process.destroyForcibly(); }
        Path wal = Path.of(database + "-wal");
        assertTrue(Files.size(wal) > 0, "The fixture must actually leave uncheckpointed committed frames");
        var receipt = StorageMaintenance.backup(database, directory.resolve("wal-snapshot.sqlite"));
        assertEquals("Committed in WAL", scalar(Path.of(receipt.file()), "SELECT name FROM projects"));
        assertEquals(sha256(Path.of(receipt.file())), receipt.sha256());
        assertFalse(Files.exists(Path.of(receipt.file() + "-wal")));
        assertFalse(Files.exists(Path.of(receipt.file() + "-shm")));
    }

    @Test
    @Timeout(35)
    void hardLinkedAliasCannotBypassAnotherProcessLeaseOrLoseItsCommittedWal() throws Exception {
        Path database = directory.resolve("live-original.db");
        Path ready = directory.resolve("writer.ready");
        Process writer = javaProbe(WalLiveWriter.class, database.toString(), directory.toString(), ready.toString());
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (!Files.exists(ready) && writer.isAlive() && System.nanoTime() < deadline) Thread.sleep(10);
            assertTrue(Files.exists(ready), "The separate SQLite owner must commit its WAL before the alias is made");
            assertTrue(Files.size(Path.of(database + "-wal")) > 0);
            Path alias = directory.resolve("different-wal-basename.db");
            try { Files.createLink(alias, database); }
            catch (UnsupportedOperationException | FileSystemException unavailable) {
                Assumptions.assumeTrue(false, "This fixture filesystem cannot create a hard link: " + unavailable.getClass().getSimpleName());
            }
            // This must fail before any SQLite open against the alias's different WAL/SHM basename.
            var storeError = assertThrows(StoreException.class, () -> new SqliteExecutionStore(alias));
            assertTrue(causedByHardLink(storeError));
            assertTrue(causedByHardLink(assertThrows(StoreException.class, () -> StorageMaintenance.inspect(alias))));
            Path refused = directory.resolve("must-not-publish.sqlite");
            assertTrue(causedByHardLink(assertThrows(StoreException.class, () -> StorageMaintenance.backup(alias, refused))));
            assertFalse(Files.exists(refused));
            assertFalse(Files.exists(Path.of(alias + "-wal")));
            assertFalse(Files.exists(Path.of(alias + "-shm")));
            assertFalse(Files.exists(Path.of(alias + ".lock")));
            Files.delete(alias);
            assertThrows(StoreConflictException.class, () -> StorageMaintenance.inspect(database),
                    "Removing the alias does not remove the other process's real database lease");
        } finally {
            writer.getOutputStream().close();
            if (!writer.waitFor(10, TimeUnit.SECONDS)) writer.destroyForcibly();
        }
        assertEquals(0, writer.exitValue(), new String(writer.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
        var backup = StorageMaintenance.backup(database, directory.resolve("after-owner-stopped.sqlite"));
        assertEquals("Committed by other process", scalar(Path.of(backup.file()), "SELECT name FROM projects"));

        Path snapshotAlias = directory.resolve("snapshot-hardlink.sqlite");
        Files.createLink(snapshotAlias, Path.of(backup.file()));
        Path restored = directory.resolve("must-not-restore.sqlite");
        assertTrue(causedByHardLink(assertThrows(StoreException.class,
                () -> StorageMaintenance.restore(snapshotAlias, backup.sha256(), restored))));
        assertFalse(Files.exists(restored));
    }

    @Test
    void corruptedDatabaseOrMalformedSnapshotHeaderCannotBecomeARecoveryCopy() throws Exception {
        Path corrupt = directory.resolve("corrupt.db");
        Files.writeString(corrupt, "not a database");
        assertThrows(StoreException.class, () -> StorageMaintenance.backup(corrupt, directory.resolve("corrupt-backup.sqlite")));
        assertFalse(Files.exists(directory.resolve("corrupt-backup.sqlite")));
        Path database = directory.resolve("source.db");
        populateUnknownOperation(database);
        var snapshot = StorageMaintenance.backup(database, directory.resolve("snapshot.sqlite"));
        Path file = Path.of(snapshot.file());
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + file); var sql = connection.createStatement()) {
            sql.execute("PRAGMA user_version=8");
        }
        assertThrows(StoreException.class, () -> StorageMaintenance.inspect(file));
        assertThrows(StoreException.class, () -> StorageMaintenance.restore(file, sha256(file), directory.resolve("invalid-copy.sqlite")));
        assertFalse(Files.exists(directory.resolve("invalid-copy.sqlite")));
        assertThrows(StoreException.class, () -> new SqliteExecutionStore(file));
    }

    private void populateUnknownOperation(Path database) {
        try (var store = new SqliteExecutionStore(database)) {
            Project project = store.createProject(new Project(UUID.randomUUID(), "Preserve 中文", directory, NOW));
            Session session = store.createSession(new Session(UUID.randomUUID(), project.id(), "native-api", NOW));
            store.saveWorkspaceAuthorization(new WorkspaceAuthorization(project.id(), directory.toString(), true, NOW));
            ManagedRun run = store.createRun(new ManagedRun(Run.queued(UUID.randomUUID(), session.id(), NOW),
                    "private historical prompt", "normal", null));
            store.claimRun(run.run().id(), directory.toString(), NOW.plusSeconds(1));
            store.saveCheckpoint(run.run().id(), new RuntimeCheckpoint("m11-fixture", "{}", "Before external effect"), NOW.plusSeconds(2));
            store.beginOperation(run.run().id(), "uncertain-action", "tool", "Keep unresolved effect", NOW.plusSeconds(3));
        }
    }

    private void createLegacy(Path database) throws Exception {
        byte[] migration;
        try (var input = getClass().getResourceAsStream("/db/migration/V001__execution_store.sql")) { migration = input.readAllBytes(); }
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database); var sql = connection.createStatement()) {
            sql.execute("CREATE TABLE schema_migrations (version INTEGER PRIMARY KEY,name TEXT NOT NULL,checksum TEXT NOT NULL,applied_at TEXT NOT NULL)");
            for (String statement : new String(migration, StandardCharsets.UTF_8).split(";")) if (!statement.isBlank()) sql.execute(statement);
            try (var insert = connection.prepareStatement("INSERT INTO schema_migrations VALUES(1,?,?,?)")) {
                insert.setString(1, "V001__execution_store.sql");
                insert.setString(2, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(migration)));
                insert.setString(3, NOW.toString()); insert.executeUpdate();
            }
            try (var insert = connection.prepareStatement("INSERT INTO projects VALUES(?,?,?,?)")) {
                insert.setString(1, UUID.randomUUID().toString()); insert.setString(2, "Legacy retained");
                insert.setString(3, directory.toString()); insert.setString(4, NOW.toString()); insert.executeUpdate();
            }
            sql.execute("PRAGMA user_version=1");
        }
    }

    private static List<List<String>> tableRows(Path path) throws Exception {
        List<List<String>> result = new ArrayList<>();
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + path)) {
            for (String table : PRESERVED_TABLES) {
                result.add(List.of(table));
                try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT * FROM " + table + " ORDER BY rowid")) {
                    while (rows.next()) {
                        List<String> row = new ArrayList<>();
                        for (int i = 1; i <= rows.getMetaData().getColumnCount(); i++) row.add(rows.getString(i));
                        result.add(row);
                    }
                }
            }
        }
        return result;
    }

    private static String scalar(Path path, String query) throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + path);
             var statement = connection.createStatement(); var rows = statement.executeQuery(query)) {
            assertTrue(rows.next()); return rows.getString(1);
        }
    }

    private static String sha256(Path path) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
    }

    private static boolean causedByHardLink(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause.getMessage() != null && cause.getMessage().contains("Hard-linked")) return true;
        }
        return false;
    }

    private static Process javaProbe(Class<?> main, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), main.getName()));
        command.addAll(List.of(args));
        return new ProcessBuilder(command).redirectErrorStream(true).start();
    }

    public static final class MaintenanceProbe {
        public static void main(String[] args) {
            try { StorageMaintenance.inspect(Path.of(args[0])); }
            catch (StoreConflictException expected) { System.exit(3); }
        }
    }

    public static final class WalCrashWriter {
        public static void main(String[] args) throws Exception {
            Connection connection = DriverManager.getConnection("jdbc:sqlite:" + Path.of(args[0]));
            connection.createStatement().execute("PRAGMA wal_autocheckpoint=0");
            try (var insert = connection.prepareStatement("INSERT INTO projects VALUES(?,?,?,?)")) {
                insert.setString(1, UUID.randomUUID().toString()); insert.setString(2, "Committed in WAL");
                insert.setString(3, args[1]); insert.setString(4, NOW.toString()); insert.executeUpdate();
            }
            Runtime.getRuntime().halt(0);
        }
    }

    public static final class WalLiveWriter {
        public static void main(String[] args) throws Exception {
            Path database = Path.of(args[0]);
            try (var initialized = new SqliteExecutionStore(database)) { }
            try (var store = new SqliteExecutionStore(database)) {
                store.createProject(new Project(UUID.randomUUID(), "Committed by other process", Path.of(args[1]), NOW));
                Files.writeString(Path.of(args[2]), "Committed");
                System.in.read();
            }
        }
    }
}
