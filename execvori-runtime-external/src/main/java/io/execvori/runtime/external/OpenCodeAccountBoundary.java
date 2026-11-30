package io.execvori.runtime.external;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteOpenMode;

/**
 * A disposable OpenCode database must not silently omit policies attached to a persisted account.
 * This examines path/schema metadata and one EXISTS bit only. No credential value, account ID,
 * provider history or cached remote policy is read, copied, migrated, changed or logged.
 *
 * The supported CLI version stores credentials under its XDG data root; older auth.json and
 * unfamiliar database schemas are refused. Operators must keep their provider account/config
 * selection stable during an attempt. This is checked at availability and again before launch.
 */
final class OpenCodeAccountBoundary {
    private static final Map<String, String> CREDENTIAL_COLUMNS = Map.of(
            "id", "TEXT", "integration_id", "TEXT", "label", "TEXT", "value", "TEXT",
            "connector_id", "TEXT", "method_id", "TEXT", "active", "INTEGER",
            "time_created", "INTEGER", "time_updated", "INTEGER");
    private static final int MAX_DIRECTORY_ENTRIES = 4096;

    private OpenCodeAccountBoundary() { }

    static void verify() throws IOException {
        verify(System.getenv(), Path.of(System.getProperty("user.home")));
    }

    static void verify(Map<String, String> environment, Path fallbackHome) throws IOException {
        Set<Path> homes = new LinkedHashSet<>();
        homes.add(absolute(fallbackHome));
        String nativeHome = System.getProperty("os.name", "").startsWith("Windows")
                ? environment.get("USERPROFILE") : environment.get("HOME");
        if (nativeHome != null && !nativeHome.isBlank()) homes.add(absolute(nativeHome));
        if (environment.containsKey("OPENCODE_TEST_HOME")) homes.add(absolute(environment.get("OPENCODE_TEST_HOME")));

        Set<Path> directories = new LinkedHashSet<>();
        for (Path home : homes) {
            directories.add(home.resolve(".local/share/opencode"));
            directories.add(home.resolve(".config/opencode"));
        }
        addXdg(directory(environment, "XDG_DATA_HOME"), directories);
        addXdg(directory(environment, "XDG_CONFIG_HOME"), directories);
        Path config = directory(environment, "OPENCODE_CONFIG_DIR");
        if (config != null) directories.add(config);
        for (Path directory : directories) inspectDirectory(directory);
    }

    private static void addXdg(Path base, Set<Path> directories) {
        if (base != null) directories.add(base.resolve("opencode"));
    }

    private static Path directory(Map<String, String> environment, String name) throws IOException {
        String value = environment.get(name);
        // XDG defaults treat an empty variable as unset. An explicitly empty config directory is
        // cwd-dependent; availability has no workspace yet and cannot validate that configuration.
        if (value == null || value.isEmpty() && name.startsWith("XDG_")) return null;
        return absolute(value);
    }

    private static Path absolute(String value) throws IOException {
        try {
            if (value == null || value.isBlank() || value.chars().anyMatch(character -> character < 32 || character == 127))
                throw new IOException("OpenCode account discovery requires explicit absolute paths");
            return absolute(Path.of(value));
        } catch (RuntimeException invalid) {
            throw new IOException("OpenCode account discovery path is invalid", invalid);
        }
    }

    private static Path absolute(Path value) throws IOException {
        if (!value.isAbsolute()) throw new IOException("OpenCode account discovery requires absolute paths");
        return value.normalize();
    }

    private static void inspectDirectory(Path directory) throws IOException {
        BasicFileAttributes info = attributes(directory);
        if (info == null) return;
        if (!info.isDirectory() || info.isSymbolicLink())
            throw new IOException("OpenCode account directory is not a canonical regular directory");
        rejectSymlinks(directory);
        int count = 0;
        try (var entries = Files.newDirectoryStream(directory)) {
            for (Path entry : entries) {
                if (++count > MAX_DIRECTORY_ENTRIES)
                    throw new IOException("OpenCode account directory exceeded its inspection limit");
                String name = entry.getFileName().toString().toLowerCase(Locale.ROOT);
                if (name.equals("auth.json") || name.equals("auth.jsonc"))
                    throw new IOException("OpenCode disposable execution does not support legacy stored authentication");
                if (databaseName(name)) inspectDatabase(entry);
                else for (String suffix : Set.of("-wal", "-shm", "-journal")) {
                    if (name.endsWith(suffix) && databaseName(name.substring(0, name.length() - suffix.length()))
                            && attributes(entry.resolveSibling(entry.getFileName().toString().substring(0,
                                    entry.getFileName().toString().length() - suffix.length()))) == null)
                        throw new IOException("OpenCode has an orphaned database journal; account state is unknown");
                }
            }
        } catch (DirectoryIteratorException failed) {
            throw new IOException("OpenCode account directory could not be inspected", failed.getCause());
        }
    }

    private static boolean databaseName(String name) {
        return name.endsWith(".db") || name.endsWith(".sqlite") || name.endsWith(".sqlite3");
    }

    private static void inspectDatabase(Path file) throws IOException {
        BasicFileAttributes before = attributes(file);
        if (before == null || !before.isRegularFile() || before.isSymbolicLink())
            throw new IOException("OpenCode account database is missing, linked or not a regular file");
        rejectSymlinks(file);
        SQLiteConfig configuration = new SQLiteConfig();
        configuration.resetOpenMode(SQLiteOpenMode.READWRITE);
        configuration.resetOpenMode(SQLiteOpenMode.CREATE);
        configuration.setOpenMode(SQLiteOpenMode.READONLY);
        configuration.setBusyTimeout(1000);
        // Encode the file URI: '?' and '#' in a real filename must not become connection options.
        String url = "jdbc:sqlite:" + file.toUri().toASCIIString();
        try (var connection = configuration.createConnection(url); var statement = connection.createStatement()) {
            statement.setQueryTimeout(2);
            statement.execute("PRAGMA query_only=ON");
            statement.execute("PRAGMA trusted_schema=OFF");
            try (var table = statement.executeQuery("SELECT type FROM sqlite_schema WHERE name = 'credential'")) {
                if (!table.next() || !"table".equals(table.getString(1)) || table.next())
                    throw new IOException("OpenCode persisted account schema is unsupported; policies cannot be verified");
            }
            Map<String, String> columns = new HashMap<>();
            try (var table = statement.executeQuery("PRAGMA table_info('credential')")) {
                while (table.next()) columns.put(table.getString("name"), table.getString("type").toUpperCase(Locale.ROOT));
            }
            if (!CREDENTIAL_COLUMNS.equals(columns))
                throw new IOException("OpenCode persisted account schema is unsupported; policies cannot be verified");
            // This is the sole credential-table query. It never selects credential/account columns.
            try (var present = statement.executeQuery("SELECT EXISTS(SELECT 1 FROM credential LIMIT 1)")) {
                if (!present.next() || present.getInt(1) != 0)
                    throw new IOException("OpenCode disposable execution cannot preserve policies attached to stored accounts");
            }
        } catch (SQLException failure) {
            throw new IOException("OpenCode persisted account state could not be verified read-only", failure);
        }
        BasicFileAttributes after = attributes(file);
        if (after == null || !after.isRegularFile() || after.isSymbolicLink()
                || !java.util.Objects.equals(before.fileKey(), after.fileKey())
                || before.size() != after.size() || !before.lastModifiedTime().equals(after.lastModifiedTime()))
            throw new IOException("OpenCode persisted account database changed during inspection");
    }

    private static void rejectSymlinks(Path path) throws IOException {
        for (Path cursor = path; cursor != null; cursor = cursor.getParent()) {
            BasicFileAttributes info = attributes(cursor);
            if (info == null || info.isSymbolicLink())
                throw new IOException("OpenCode account discovery path is missing or contains a symlink");
        }
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        try { return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS); }
        catch (NoSuchFileException missing) { return null; }
    }
}
