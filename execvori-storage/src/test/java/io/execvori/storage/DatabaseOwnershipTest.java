package io.execvori.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreException;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

class DatabaseOwnershipTest {
    @TempDir Path temporary;

    @Test
    @Timeout(20)
    void ownershipRejectsSameJvmAndAnotherProcessThenReleasesOnClose() throws Exception {
        Path database = temporary.resolve("owned.db");
        try (var store = new SqliteExecutionStore(database)) {
            assertThrows(StoreConflictException.class, () -> new SqliteExecutionStore(database));
            String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            Process process = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                    OwnershipProbe.class.getName(), database.toString()).redirectErrorStream(true).start();
            try {
                assertTrue(process.waitFor(10, TimeUnit.SECONDS), "Ownership probe did not terminate");
                assertEquals(3, process.exitValue(), new String(process.getInputStream().readAllBytes()));
            } finally {
                process.destroyForcibly();
            }
        }
        try (var reopened = new SqliteExecutionStore(database)) {
            assertTrue(reopened.listProjects(1, 0).isEmpty());
        }
    }

    @Test
    void futureSchemaAndChangedMigrationChecksumAreRejectedWithoutKeepingTheLease() throws Exception {
        Path future = temporary.resolve("future.db");
        try (var ignored = new SqliteExecutionStore(future)) { }
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + future); var sql = db.createStatement()) {
            sql.execute("PRAGMA user_version=" + (SchemaMigrator.currentVersion() + 1));
        }
        assertThrows(StoreException.class, () -> new SqliteExecutionStore(future));
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + future); var sql = db.createStatement()) {
            sql.execute("PRAGMA user_version=" + SchemaMigrator.currentVersion());
        }
        try (var ignored = new SqliteExecutionStore(future)) { }

        Path checksum = temporary.resolve("checksum.db");
        try (var ignored = new SqliteExecutionStore(checksum)) { }
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + checksum); var sql = db.createStatement()) {
            sql.execute("UPDATE schema_migrations SET checksum='tampered'");
        }
        StoreException error = assertThrows(StoreException.class, () -> new SqliteExecutionStore(checksum));
        assertTrue(error.getMessage().contains("checksum"));
        // A failed open releases the process lock, so the next failure remains the schema error.
        StoreException repeated = assertThrows(StoreException.class, () -> new SqliteExecutionStore(checksum));
        assertEquals(error.getClass(), repeated.getClass());
        assertEquals(error.getMessage(), repeated.getMessage());
    }

    public static final class OwnershipProbe {
        public static void main(String[] args) {
            try (var ignored = new SqliteExecutionStore(Path.of(args[0]))) {
                System.exit(0);
            } catch (StoreConflictException expected) {
                System.exit(3);
            }
        }
    }
}
