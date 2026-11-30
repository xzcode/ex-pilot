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
 * Proves that excluding optional Claude setting sources does not omit existing local policy.
 * Only known path metadata is inspected; no setting, instruction or credential is opened.
 * Managed settings remain the CLI's responsibility and are neither excluded nor changed here.
 * This assumes trusted CLI code and stable host configuration, not an operating-system sandbox.
 */
final class ClaudePreflight {
    private static final List<String> PROJECT_SOURCES = List.of(
            ".claude/settings.json", ".claude/settings.local.json", "CLAUDE.md", "CLAUDE.local.md",
            ".claude/CLAUDE.md", ".claude/rules", "AGENTS.md", ".claude/AGENTS.md");
    private static final List<String> USER_SOURCES = List.of(
            "settings.json", "settings.local.json", "CLAUDE.md", "CLAUDE.local.md", "rules");

    private ClaudePreflight() { }

    static void verify(Path workspace) throws IOException {
        verify(workspace, System.getenv(), Path.of(System.getProperty("user.home")));
    }

    /** Injectable discovery inputs keep fixtures away from the operator's actual account. */
    static void verify(Path workspace, Map<String, String> environment, Path fallbackHome) throws IOException {
        Path root = canonicalWorkspace(workspace);
        for (String variable : List.of("GIT_DIR", "GIT_COMMON_DIR", "GIT_WORK_TREE")) {
            String value = environment.get(variable);
            if (value != null && !value.isEmpty())
                throw new IOException("Claude cannot verify optional policy discovery with " + variable + " set");
        }
        for (Path directory = root; directory != null; directory = directory.getParent()) {
            inspectProjectSources(directory);
            inspectGitContext(directory);
        }

        String homeValue = System.getProperty("os.name", "").startsWith("Windows")
                ? environment.get("USERPROFILE") : environment.get("HOME");
        Path nativeHome = homeValue == null ? absolutePath(fallbackHome.toString(), "home")
                : absolutePath(homeValue, "home");
        Set<Path> configDirectories = new LinkedHashSet<>();
        configDirectories.add(nativeHome.resolve(".claude"));
        if (environment.containsKey("CLAUDE_CONFIG_DIR"))
            configDirectories.add(absolutePath(environment.get("CLAUDE_CONFIG_DIR"), "CLAUDE_CONFIG_DIR"));
        for (Path configDirectory : configDirectories)
            for (String source : USER_SOURCES) rejectPresent(configDirectory.resolve(source));
    }

    /**
     * Read/Edit/Write can discover instructions below the initial cwd. Call after canonical tool
     * path validation and before every permission response; only the target's ancestors are read.
     * The caller separately rejects writes to instruction and configuration files themselves.
     */
    static void verifyFileSources(Path workspace, Path canonicalTarget) throws IOException {
        Path root = canonicalWorkspace(workspace);
        Path target = canonicalTarget.toAbsolutePath().normalize();
        if (!target.equals(canonicalTarget) || !target.startsWith(root) || target.equals(root))
            throw new IOException("Claude requires a canonical workspace file for instruction discovery");
        for (Path directory = target.getParent(); directory != null && directory.startsWith(root);
                directory = directory.getParent()) {
            inspectProjectSources(directory);
            inspectGitContext(directory);
        }
    }

    private static Path canonicalWorkspace(Path workspace) throws IOException {
        Path root = workspace.toAbsolutePath().normalize();
        if (root.getParent() == null || !root.equals(workspace) || !root.equals(root.toRealPath())
                || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Claude requires an existing canonical workspace directory");
        return root;
    }

    private static Path absolutePath(String value, String label) throws IOException {
        try {
            if (value == null || value.isBlank() || value.chars().anyMatch(character -> character < 32 || character == 127))
                throw new IOException("Claude discovery requires an explicit absolute " + label + " path");
            Path path = Path.of(value);
            if (!path.isAbsolute()) throw new IOException("Claude discovery requires an explicit absolute " + label + " path");
            return path.normalize();
        } catch (RuntimeException invalid) {
            throw new IOException("Claude discovery path is invalid: " + label, invalid);
        }
    }

    private static void inspectProjectSources(Path directory) throws IOException {
        for (String source : PROJECT_SOURCES) rejectPresent(directory.resolve(source));
    }

    private static void inspectGitContext(Path directory) throws IOException {
        Path git = directory.resolve(".git");
        BasicFileAttributes info = attributes(git);
        if (info == null) return;
        // Since Claude 2.1.211, local settings in a linked worktree may be inherited from the
        // main checkout. A metadata-only check cannot verify that external source. Never parse
        // or follow its gitdir/commondir indirection and then silently omit the main policy.
        if (!info.isDirectory() || info.isSymbolicLink())
            throw new IOException("Claude linked or indirect Git workspaces require unsupported policy discovery: " + git);
        if (attributes(git.resolve("commondir")) != null)
            throw new IOException("Claude shared Git metadata requires unsupported policy discovery: " + git);
    }

    private static void rejectPresent(Path candidate) throws IOException {
        // Walking each component with NOFOLLOW_LINKS also rejects dangling linked parents;
        // Files.exists(candidate) alone would misclassify an uninspectable source as absent.
        Path cursor = candidate.getRoot();
        for (Path segment : candidate) {
            cursor = cursor.resolve(segment);
            BasicFileAttributes info = attributes(cursor);
            if (info == null) return;
            if (info.isSymbolicLink() || !cursor.equals(candidate) && !info.isDirectory())
                throw new IOException("Claude optional policy source cannot be verified without following an indirect path: " + candidate);
        }
        throw new IOException("Claude scoped execution cannot omit an existing optional setting or instruction source: " + candidate);
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        try { return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS); }
        catch (NoSuchFileException missing) { return null; }
    }
}
