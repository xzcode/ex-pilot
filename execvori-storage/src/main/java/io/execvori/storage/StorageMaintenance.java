package io.execvori.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteConnection;

/**
 * Offline, single-owner database maintenance. Snapshots retain all history but are deliberately
 * unbootable: restoring an older queue, guard or revocation state must not authorize old effects.
 * No operator configuration, provider credentials or TLS private keys are copied.
 */
public final class StorageMaintenance {
    private static final int BACKUP_APPLICATION_ID = 0x4558424b; // EXBK
    private static final int RECOVERY_APPLICATION_ID = 0x45585251; // EXRQ
    private static final int SNAPSHOT_HEADER_VERSION = Integer.MAX_VALUE;
    private static final ObjectMapper JSON = new ObjectMapper();

    private StorageMaintenance() { }

    public enum SnapshotKind { DATABASE, BACKUP, RECOVERY_COPY }

    public record DatabaseInfo(String database, int schemaVersion, int supportedSchemaVersion,
                               int headerVersion, SnapshotKind kind, boolean upgradeRequired,
                               boolean recoveryQuarantined, String integrity, long bytes) { }

    public record SnapshotReceipt(String source, String file, String manifest, int schemaVersion,
                                  int supportedSchemaVersion, long bytes, String sha256,
                                  boolean consistent, boolean recoveryQuarantined, SnapshotKind kind,
                                  String createdAt) { }

    public static int supportedSchemaVersion() { return SchemaMigrator.currentVersion(); }

    /** Inspect a stopped database without migrating it or changing its journal mode. */
    public static DatabaseInfo inspect(Path database) {
        try (DatabaseLease lease = DatabaseLease.acquireExisting(database);
             Connection source = readOnly(lease.database())) {
            source.setAutoCommit(false);
            return inspectConnection(source, lease.database(), true);
        } catch (SQLException | IOException error) {
            throw new StoreException("Cannot inspect the stopped execution database", error);
        }
    }

    /** Make a consistent, private snapshot of a stopped ordinary execution database. */
    public static SnapshotReceipt backup(Path database, Path destination) {
        Objects.requireNonNull(destination, "destination");
        try (DatabaseLease lease = DatabaseLease.acquireExisting(database);
             Connection source = readOnly(lease.database())) {
            source.setAutoCommit(false);
            DatabaseInfo info = inspectConnection(source, lease.database(), true);
            requireDatabase(info);
            if (info.schemaVersion() == 0) throw new StoreException("An empty database has no execution state to back up");
            return backupOwned(source, lease.database(), info.schemaVersion(), destination);
        } catch (SQLException | IOException error) {
            throw new StoreException("Cannot back up the stopped execution database", error);
        }
    }

    /**
     * Restore a checksum-selected snapshot into a new, quarantined recovery copy. Existing files
     * are never replaced. This does not restore authorization to run old tasks or use old devices.
     */
    public static SnapshotReceipt restore(Path backup, String expectedSha256, Path newDestination) {
        Objects.requireNonNull(newDestination, "newDestination");
        if (expectedSha256 == null || !expectedSha256.matches("[0-9a-fA-F]{64}")) {
            throw new IllegalArgumentException("Restore requires the complete expected snapshot SHA-256");
        }
        Path staged = null;
        try (DatabaseLease sourceLease = DatabaseLease.acquireExisting(backup);
             DatabaseLease targetLease = DatabaseLease.reserveNew(newDestination)) {
            Path source = sourceLease.database(), target = targetLease.database();
            refuseSidecars(source);
            refuseDestinationFiles(target);
            staged = privateTemporary(target.getParent());
            // Hash the private copied bytes, not an earlier view of a mutable source path.
            copyIntoExisting(source, staged);
            if (!MessageDigest.isEqual(HexFormat.of().parseHex(expectedSha256),
                    HexFormat.of().parseHex(sha256(staged)))) {
                throw new StoreException("Snapshot SHA-256 does not match; recovery was not published");
            }
            int schema;
            try (Connection copied = readOnly(staged)) {
                DatabaseInfo info = inspectConnection(copied, staged, true);
                if (info.kind() == SnapshotKind.DATABASE) {
                    throw new StoreException("Restore requires a verified snapshot; create a backup first");
                }
                schema = info.schemaVersion();
            }
            markSnapshot(staged, SnapshotKind.RECOVERY_COPY);
            return publish(staged, source, target, schema, SnapshotKind.RECOVERY_COPY);
        } catch (SQLException | IOException error) {
            throw new StoreException("Cannot restore the snapshot to a new quarantined copy", error);
        } finally {
            deleteTemporary(staged);
        }
    }

    /** Called only while the normal store already owns its database lease, before write-open. */
    static SnapshotReceipt prepareUpgrade(Path database) throws SQLException, IOException {
        try (Connection source = readOnly(database)) {
            source.setAutoCommit(false);
            DatabaseInfo info = inspectConnection(source, database, false);
            requireDatabase(info);
            if (info.schemaVersion() == 0 || !info.upgradeRequired()) return null;
            requireIntegrity(source);
            Path directory = database.resolveSibling(database.getFileName() + ".backups");
            createPrivateDirectory(directory);
            String filename = "pre-v" + info.schemaVersion() + "-to-v" + supportedSchemaVersion()
                    + "-" + Instant.now().toString().replace(':', '-') + "-" + UUID.randomUUID() + ".sqlite";
            return backupOwned(source, database, info.schemaVersion(), directory.resolve(filename));
        }
    }

    private static SnapshotReceipt backupOwned(Connection source, Path database, int schema, Path destination)
            throws SQLException, IOException {
        Path staged = null;
        try (DatabaseLease targetLease = DatabaseLease.reserveNew(destination)) {
            Path target = targetLease.database();
            refuseDestinationFiles(target);
            staged = privateTemporary(target.getParent());
            int result = source.unwrap(SQLiteConnection.class).getDatabase().backup("main", staged.toString(), null);
            if (result != 0) throw new StoreException("SQLite did not complete the consistent snapshot");
            try (Connection copied = readOnly(staged)) {
                if (SchemaMigrator.inspect(copied) != schema) {
                    throw new StoreException("Snapshot schema does not match its source transaction");
                }
                requireIntegrity(copied);
            }
            markSnapshot(staged, SnapshotKind.BACKUP);
            return publish(staged, database, target, schema, SnapshotKind.BACKUP);
        } finally {
            deleteTemporary(staged);
        }
    }

    private static SnapshotReceipt publish(Path staged, Path source, Path target, int schema, SnapshotKind kind)
            throws IOException, SQLException {
        try (Connection copied = readOnly(staged)) {
            DatabaseInfo verified = inspectConnection(copied, staged, true);
            if (verified.schemaVersion() != schema || verified.kind() != kind) {
                throw new StoreException("Snapshot metadata verification failed");
            }
        }
        String digest = sha256(staged);
        Path manifest = manifest(target);
        SnapshotReceipt receipt = new SnapshotReceipt(source.toString(), target.toString(), manifest.toString(),
                schema, supportedSchemaVersion(), Files.size(staged), digest, true, true, kind, Instant.now().toString());
        // CREATE_NEW prevents replacement even if another file appears after the initial checks.
        // A failed publication retains its quarantined partial target; it is never called complete.
        try (FileChannel output = createPrivateFile(target); FileChannel input = FileChannel.open(staged)) {
            ByteBuffer buffer = ByteBuffer.allocate(64 * 1024);
            while (input.read(buffer) != -1) {
                buffer.flip();
                while (buffer.hasRemaining()) output.write(buffer);
                buffer.clear();
            }
            output.force(true);
        }
        if (!digest.equals(sha256(target))) throw new StoreException("Published snapshot checksum verification failed");
        byte[] metadata = JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(receipt);
        try (FileChannel output = createPrivateFile(manifest)) {
            ByteBuffer buffer = ByteBuffer.wrap(metadata);
            while (buffer.hasRemaining()) output.write(buffer);
            output.force(true);
        }
        return receipt;
    }

    private static DatabaseInfo inspectConnection(Connection connection, Path path, boolean integrity)
            throws SQLException, IOException {
        int applicationId = pragmaInt(connection, "application_id");
        int headerVersion = pragmaInt(connection, "user_version");
        SnapshotKind kind;
        int schema;
        if (applicationId == BACKUP_APPLICATION_ID || applicationId == RECOVERY_APPLICATION_ID) {
            if (headerVersion != SNAPSHOT_HEADER_VERSION) throw new StoreException("Snapshot container header is incompatible");
            kind = applicationId == BACKUP_APPLICATION_ID ? SnapshotKind.BACKUP : SnapshotKind.RECOVERY_COPY;
            schema = SchemaMigrator.inspectSnapshotHistory(connection);
            try (var statement = connection.createStatement(); var rows = statement.executeQuery("PRAGMA journal_mode")) {
                if (!rows.next() || !"delete".equalsIgnoreCase(rows.getString(1))) {
                    throw new StoreException("Snapshot must be self-contained without a write-ahead log");
                }
            }
        } else {
            if (applicationId != 0) throw new StoreException("Database application identity is not recognized");
            kind = SnapshotKind.DATABASE;
            schema = SchemaMigrator.inspect(connection);
        }
        if (integrity) requireIntegrity(connection);
        return new DatabaseInfo(path.toString(), schema, supportedSchemaVersion(), headerVersion, kind,
                kind == SnapshotKind.DATABASE && schema < supportedSchemaVersion(), kind != SnapshotKind.DATABASE,
                integrity ? "ok" : "not-checked", Files.size(path));
    }

    private static void requireDatabase(DatabaseInfo info) {
        if (info.recoveryQuarantined()) {
            throw new StoreException("Snapshot is quarantined; it cannot start an execution store or replay historical work");
        }
    }

    private static int pragmaInt(Connection connection, String pragma) throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("PRAGMA " + pragma)) {
            if (!rows.next()) throw new StoreException("Database metadata is unavailable");
            return rows.getInt(1);
        }
    }

    private static void requireIntegrity(Connection connection) throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("PRAGMA integrity_check")) {
            if (!rows.next() || !"ok".equalsIgnoreCase(rows.getString(1)) || rows.next()) {
                throw new StoreException("Database integrity validation failed");
            }
        }
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("PRAGMA foreign_key_check")) {
            if (rows.next()) throw new StoreException("Database foreign-key validation failed");
        }
    }

    private static void markSnapshot(Path path, SnapshotKind kind) throws SQLException {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + path.toUri());
             var statement = connection.createStatement()) {
            statement.execute("PRAGMA journal_mode=DELETE");
            statement.execute("PRAGMA synchronous=FULL");
            connection.setAutoCommit(false);
            try {
                statement.execute("PRAGMA application_id=" + (kind == SnapshotKind.BACKUP
                        ? BACKUP_APPLICATION_ID : RECOVERY_APPLICATION_ID));
                statement.execute("PRAGMA user_version=" + SNAPSHOT_HEADER_VERSION);
                connection.commit();
            } catch (SQLException | RuntimeException error) {
                try { connection.rollback(); } catch (SQLException suppressed) { error.addSuppressed(suppressed); }
                throw error;
            }
        }
    }

    private static Connection readOnly(Path path) throws SQLException {
        SQLiteConfig config = new SQLiteConfig();
        config.setReadOnly(true);
        config.setBusyTimeout(5000);
        return DriverManager.getConnection("jdbc:sqlite:" + path.toUri(), config.toProperties());
    }

    private static Path manifest(Path target) { return target.resolveSibling(target.getFileName() + ".manifest.json"); }

    private static void refuseDestinationFiles(Path target) {
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) || Files.exists(manifest(target), LinkOption.NOFOLLOW_LINKS)) {
            throw new StoreConflictException("The snapshot destination or its manifest already exists; choose a new file");
        }
        refuseSidecars(target);
    }

    private static void refuseSidecars(Path target) {
        for (String suffix : new String[]{"-wal", "-shm", "-journal"}) {
            if (Files.exists(target.resolveSibling(target.getFileName() + suffix), LinkOption.NOFOLLOW_LINKS)) {
                throw new StoreConflictException("Snapshot path has SQLite sidecar files; no file was replaced");
            }
        }
    }

    private static Path privateTemporary(Path parent) throws IOException {
        Path path = Files.createTempFile(parent, ".execvori-snapshot-", ".sqlite");
        DatabaseLease.restrictPermissions(path);
        return path;
    }

    private static FileChannel createPrivateFile(Path path) throws IOException {
        var options = Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        if (Files.getFileStore(path.getParent()).supportsFileAttributeView("posix")) {
            return FileChannel.open(path, options, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        }
        FileChannel channel = FileChannel.open(path, options);
        try {
            DatabaseLease.restrictPermissions(path);
            return channel;
        } catch (IOException | RuntimeException error) {
            try { channel.close(); } catch (IOException suppressed) { error.addSuppressed(suppressed); }
            throw error;
        }
    }

    private static void createPrivateDirectory(Path directory) throws IOException {
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.getFileStore(directory.getParent()).supportsFileAttributeView("posix")) {
                Files.createDirectory(directory, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            } else Files.createDirectory(directory);
        }
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new StoreException("Upgrade backup directory must be an ordinary directory");
        }
    }

    private static void copyIntoExisting(Path source, Path destination) throws IOException {
        try (var input = Files.newInputStream(source); var output = Files.newOutputStream(destination,
                StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            input.transferTo(output);
        }
    }

    private static String sha256(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (var input = new DigestInputStream(Files.newInputStream(file), digest)) {
                input.transferTo(java.io.OutputStream.nullOutputStream());
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }

    private static void deleteTemporary(Path staged) {
        if (staged == null) return;
        try { Files.deleteIfExists(staged); } catch (IOException ignored) { }
        for (String suffix : new String[]{"-wal", "-shm", "-journal"}) {
            try { Files.deleteIfExists(staged.resolveSibling(staged.getFileName() + suffix)); } catch (IOException ignored) { }
        }
    }
}
