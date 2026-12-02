package io.execvori.runtime.external;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class OpenCodeAccountBoundaryTest {
    @TempDir Path temporary;
    private static final String SCHEMA = "CREATE TABLE credential (id TEXT PRIMARY KEY, integration_id TEXT, "
            + "label TEXT NOT NULL, value TEXT NOT NULL, connector_id TEXT, method_id TEXT, active INTEGER, "
            + "time_created INTEGER NOT NULL, time_updated INTEGER NOT NULL)";

    private Path home() throws IOException { return Files.createTempDirectory(temporary, "home-").toRealPath(); }
    private Path data(Path home) throws IOException { return Files.createDirectories(home.resolve(".local/share/opencode")); }
    private Connection database(Path path) throws Exception {
        Files.createDirectories(path.getParent());
        return DriverManager.getConnection("jdbc:sqlite:" + path.toUri().toASCIIString());
    }
    private void emptyDatabase(Path path) throws Exception {
        try (var connection = database(path); var statement = connection.createStatement()) { statement.execute(SCHEMA); }
    }
    private void insertCredential(Connection connection) throws Exception {
        try (var statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO credential(id,integration_id,label,value,time_created,time_updated) "
                    + "VALUES('fixture','fixture','fixture','SENTINEL-NEVER-RETURNED',1,1)");
        }
    }

    @Test void acceptsMissingOrKnownEmptyAccountStoresWithoutCreatingOrChangingFiles() throws Exception {
        Path home = home();
        OpenCodeAccountBoundary.verify(Map.of(), home);
        assertFalse(Files.exists(home.resolve(".local")));
        Path file = data(home).resolve("opencode.db");
        emptyDatabase(file);
        byte[] before = Files.readAllBytes(file);
        var modified = Files.getLastModifiedTime(file);
        List<Path> entries;
        try (var files = Files.list(file.getParent())) { entries = files.sorted().toList(); }
        OpenCodeAccountBoundary.verify(Map.of(), home);
        assertArrayEquals(before, Files.readAllBytes(file));
        assertEquals(modified, Files.getLastModifiedTime(file));
        try (var files = Files.list(file.getParent())) { assertEquals(entries, files.sorted().toList()); }
    }

    @Test void refusesAnyPersistedAccountWithoutReturningItsIdentityOrCredentialValue() throws Exception {
        Path home = home(), file = data(home).resolve("opencode.db");
        emptyDatabase(file);
        try (var connection = database(file)) { insertCredential(connection); }
        byte[] before = Files.readAllBytes(file);
        IOException failure = assertThrows(IOException.class, () -> OpenCodeAccountBoundary.verify(Map.of(), home));
        assertTrue(failure.getMessage().contains("policies attached to stored accounts"));
        assertFalse(failure.toString().contains("SENTINEL"));
        assertFalse(failure.toString().contains("fixture"));
        assertArrayEquals(before, Files.readAllBytes(file));
    }

    @Test void seesCredentialsCommittedToWalWithoutCheckpointingThem() throws Exception {
        Path home = home(), file = data(home).resolve("opencode.db");
        try (var writer = database(file); var statement = writer.createStatement()) {
            statement.execute("PRAGMA journal_mode=WAL");
            statement.execute("PRAGMA wal_autocheckpoint=0");
            statement.execute(SCHEMA);
            insertCredential(writer);
            assertTrue(Files.exists(file.resolveSibling("opencode.db-wal")));
            IOException failure = assertThrows(IOException.class, () -> OpenCodeAccountBoundary.verify(Map.of(), home));
            assertTrue(failure.getMessage().contains("stored accounts"), failure::getMessage);
            try (var count = statement.executeQuery("SELECT COUNT(*) FROM credential")) {
                assertTrue(count.next()); assertEquals(1, count.getInt(1));
            }
        }
    }

    @Test void refusesLegacyAuthenticationUnknownSchemasAndUnfamiliarDatabaseFiles() throws Exception {
        for (String name : List.of("auth.json", "auth.jsonc", "opencode.db", "another.sqlite3")) {
            Path home = home(), file = data(home).resolve(name);
            Files.writeString(file, "Fixture content must remain unchanged.");
            assertThrows(IOException.class, () -> OpenCodeAccountBoundary.verify(Map.of(), home));
            assertEquals("Fixture content must remain unchanged.", Files.readString(file));
        }
        Path home = home(), file = data(home).resolve("opencode.db");
        try (var connection = database(file); var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE credential (value TEXT)");
        }
        assertThrows(IOException.class, () -> OpenCodeAccountBoundary.verify(Map.of(), home));
    }

    @Test void inspectsBothDefaultAndCustomXdgRootsInsteadOfHidingAnExistingAccount() throws Exception {
        Path home = home(), custom = Files.createTempDirectory(temporary, "custom-data-").toRealPath();
        Path file = data(home).resolve("opencode.db");
        emptyDatabase(file);
        try (var connection = database(file)) { insertCredential(connection); }
        assertThrows(IOException.class, () -> OpenCodeAccountBoundary.verify(Map.of("XDG_DATA_HOME", custom.toString()), home));

        Path otherHome = home(), customFile = Files.createDirectories(custom.resolve("opencode")).resolve("custom.db");
        emptyDatabase(customFile);
        try (var connection = database(customFile)) { insertCredential(connection); }
        assertThrows(IOException.class, () -> OpenCodeAccountBoundary.verify(Map.of("XDG_DATA_HOME", custom.toString()), otherHome));
    }

    @Test void inspectsConfigOverridesAndDoesNotInterpretFilenameQueryCharactersAsSqliteOptions() throws Exception {
        Path home = home(), custom = Files.createTempDirectory(temporary, "custom-config-").toRealPath();
        Path file = custom.resolve(System.getProperty("os.name", "").startsWith("Windows") ? "accounts space.db" : "accounts?mode=rwc# .db");
        emptyDatabase(file);
        OpenCodeAccountBoundary.verify(Map.of("OPENCODE_CONFIG_DIR", custom.toString()), home);
        Files.writeString(custom.resolve("auth.json"), "Legacy configuration stays untouched.");
        assertThrows(IOException.class, () -> OpenCodeAccountBoundary.verify(Map.of("OPENCODE_CONFIG_DIR", custom.toString()), home));
        assertThrows(IOException.class, () -> OpenCodeAccountBoundary.verify(Map.of("XDG_DATA_HOME", "relative"), home));
    }

    @Test void refusesSymlinkedStoresAndOrphanedJournals() throws Exception {
        Path home = home(), directory = data(home);
        Files.writeString(directory.resolve("missing.db-wal"), "Incomplete account state.");
        assertThrows(IOException.class, () -> OpenCodeAccountBoundary.verify(Map.of(), home));
        Files.delete(directory.resolve("missing.db-wal"));
        Path external = temporary.resolve("linked.db");
        emptyDatabase(external);
        boolean symlinks = true;
        try { Files.createSymbolicLink(directory.resolve("opencode.db"), external); }
        catch (UnsupportedOperationException | java.nio.file.FileSystemException unsupported) { symlinks = false; }
        assumeTrue(symlinks, "Symbolic links are unavailable on this test host");
        assertThrows(IOException.class, () -> OpenCodeAccountBoundary.verify(Map.of(), home));
    }
}
