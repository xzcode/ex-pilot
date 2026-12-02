package io.execvori.runtime.external;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Refuses unsupported automatic project configuration before starting OpenCode. This only examines
 * path metadata; it never opens configuration, instructions or credentials. It is a startup check,
 * not a filesystem sandbox: the guard also verifies effective plugins/agents and instruction sources
 * immediately before model requests and uses its own scoped file executors.
 */
final class OpenCodePreflight {
    private static final List<String> PROJECT_SOURCES = List.of(
            "opencode.json", "opencode.jsonc", ".opencode", ".agents");

    private OpenCodePreflight() { }

    static void verify(Path workspace) throws IOException {
        verify(workspace, System.getenv(), Path.of(System.getProperty("user.home")));
    }

    /** The fallback home is injectable so tests never inspect the operator's actual home. */
    static void verify(Path workspace, Map<String, String> environment, Path fallbackHome) throws IOException {
        Path root = workspace.toAbsolutePath().normalize();
        if (root.getParent() == null || !root.equals(workspace) || !root.equals(root.toRealPath())
                || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("OpenCode requires an existing canonical workspace directory");

        // ConfigDiscovery walks all ancestors, even above the Git top level. Refusing a source
        // preserves its policies; silently switching project configuration off would not.
        for (Path directory = root; directory != null; directory = directory.getParent()) {
            for (String name : PROJECT_SOURCES) {
                if (attributes(directory.resolve(name)) != null)
                    throw new IOException("OpenCode automatic project configuration is unsupported in scoped execution: "
                            + directory.resolve(name));
            }
        }

        // OpenCode uses XDG paths on all supported desktop platforms. OPENCODE_TEST_HOME changes
        // instruction discovery's home but does not change the XDG config root established at boot.
        Path nativeHome = nativeHome(environment, fallbackHome, root);
        Path instructionHome = environment.containsKey("OPENCODE_TEST_HOME")
                ? environmentPath(environment.get("OPENCODE_TEST_HOME"), root) : nativeHome;
        if (attributes(instructionHome) != null) instructionHome = instructionHome.toRealPath();
        Path configDirectory = environment.containsKey("OPENCODE_CONFIG_DIR")
                ? environmentPath(environment.get("OPENCODE_CONFIG_DIR"), root)
                : configuredBase(environment.get("XDG_CONFIG_HOME"), nativeHome.resolve(".config"), root)
                        .resolve("opencode");

        Set<Path> instructions = new LinkedHashSet<>();
        instructions.add(root.resolve("AGENTS.md"));
        // Project instruction discovery stops at home when the repo is beneath it, otherwise at
        // the Git root. Checking every parent is conservative if the CLI canonicalizes differently.
        if (root.startsWith(instructionHome)) {
            for (Path directory = root.getParent(); directory != null && directory.startsWith(instructionHome);
                    directory = directory.getParent())
                instructions.add(directory.resolve("AGENTS.md"));
        }
        instructions.add(configDirectory.resolve("AGENTS.md"));
        for (Path instruction : instructions) inspectInstruction(instruction.normalize(), root);
    }

    private static Path nativeHome(Map<String, String> environment, Path fallback, Path root) throws IOException {
        String nativeValue = System.getProperty("os.name", "").startsWith("Windows")
                ? environment.get("USERPROFILE") : environment.get("HOME");
        if (nativeValue == null || nativeValue.isBlank()) return fallback.toAbsolutePath().normalize();
        return environmentPath(nativeValue, root);
    }

    private static Path configuredBase(String value, Path fallback, Path root) throws IOException {
        return value == null || value.isEmpty() ? fallback : environmentPath(value, root);
    }

    private static Path environmentPath(String value, Path root) throws IOException {
        try {
            if (value == null || value.indexOf('\0') >= 0)
                throw new IOException("OpenCode discovery path is invalid");
            Path supplied = Path.of(value);
            return (supplied.isAbsolute() ? supplied : root.resolve(supplied)).normalize();
        } catch (RuntimeException invalid) {
            throw new IOException("OpenCode discovery path is invalid", invalid);
        }
    }

    private static void inspectInstruction(Path candidate, Path root) throws IOException {
        BasicFileAttributes info = attributes(candidate);
        if (info == null) return;
        if (!info.isRegularFile() || info.isSymbolicLink())
            throw new IOException("OpenCode automatic instructions must be a regular file without symlinks: " + candidate);
        for (Path cursor = candidate; cursor != null; cursor = cursor.getParent()) {
            BasicFileAttributes ancestor = attributes(cursor);
            if (ancestor == null || ancestor.isSymbolicLink())
                throw new IOException("OpenCode automatic instruction path changed or contains a symlink: " + candidate);
        }
        Path actual = candidate.toRealPath();
        if (!candidate.startsWith(root) || !actual.startsWith(root))
            throw new IOException("OpenCode would load instructions outside the authorized workspace: " + candidate);
        // Apply the same protected-metadata restriction as the file tools, including a custom
        // global config directory that points into an otherwise authorized workspace.
        // Node's guard checks native fstat link counts before an instruction can reach a model;
        // the JDK has no portable equivalent on Windows. Unix counts are still checked here.
        new WorkspaceBoundary(root, false).path(candidate.toString(), false);
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        try { return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS); }
        catch (NoSuchFileException missing) { return null; }
    }
}
