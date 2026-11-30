package io.execvori.runtime.external;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;

/** Lexical and canonical validation, repeated immediately before each approval. No symlink writes. */
final class WorkspaceBoundary {
    private static final Set<String> PROTECTED = Set.of(".git", ".claude", ".opencode", ".agents", ".execvori");
    private final Path root;
    private final boolean requirePortableLinkCheck;
    WorkspaceBoundary(Path root) { this(root, true); }
    WorkspaceBoundary(Path root, boolean requirePortableLinkCheck) { this.root = root; this.requirePortableLinkCheck = requirePortableLinkCheck; }

    Path path(String value, boolean write) throws IOException {
        if (value == null || value.isBlank() || value.chars().anyMatch(character -> character < 32 || character == 127))
            throw new IOException("Missing scoped path");
        // Providers recognize their own home, location and machine path syntax; the JDK does not.
        if (value.startsWith("~") || value.startsWith("$") || value.matches("^[A-Za-z][A-Za-z0-9_-]*:.*") && !value.matches("^[A-Za-z]:[\\\\/].*"))
            throw new IOException("Provider-specific path syntax is unsupported");
        Path supplied;
        try { supplied = Path.of(value); }
        catch (java.nio.file.InvalidPathException invalid) { throw new IOException("Unsupported filesystem path syntax"); }
        Path target = (supplied.isAbsolute() ? supplied : root.resolve(supplied)).normalize();
        if (!target.startsWith(root) || target.equals(root) && write) throw new IOException("Out-of-workspace path");
        Path cursor = root;
        for (Path segment : root.relativize(target)) {
            String name = segment.toString().toLowerCase(Locale.ROOT);
            if (name.endsWith(".") || name.endsWith(" ") || name.indexOf(':') >= 0)
                throw new IOException("Ambiguous filesystem path aliases are unsupported");
            if (PROTECTED.contains(name) || name.startsWith(".env") || name.equals("opencode.json") || name.equals("opencode.jsonc"))
                throw new IOException("Protected workspace metadata");
            if (write && Set.of("agents.md", "claude.md", "claude.local.md").contains(name))
                throw new IOException("Instruction changes require a separate workflow");
            cursor = cursor.resolve(segment);
            if (Files.isSymbolicLink(cursor)) throw new IOException("Symlink access is not supported");
            if (Files.exists(cursor, LinkOption.NOFOLLOW_LINKS)) {
                Path canonical = cursor.toRealPath();
                if (!canonical.startsWith(root)) throw new IOException("Canonical path escaped workspace");
                for (Path canonicalSegment : root.relativize(canonical)) {
                    String canonicalName = canonicalSegment.toString().toLowerCase(Locale.ROOT);
                    if (PROTECTED.contains(canonicalName) || canonicalName.startsWith(".env"))
                        throw new IOException("Canonical path reaches protected metadata");
                }
                if (Files.isRegularFile(cursor, LinkOption.NOFOLLOW_LINKS)) {
                    try {
                        if (((Number) Files.getAttribute(cursor, "unix:nlink", LinkOption.NOFOLLOW_LINKS)).longValue() != 1)
                            throw new IOException("Hard-linked files are unsupported");
                    } catch (UnsupportedOperationException unsupported) {
                        // Java has no portable link-count attribute. Refuse an unverifiable existing
                        // file; the OpenCode Node executor has a native cross-platform fstat check.
                        if (requirePortableLinkCheck) throw new IOException("This filesystem cannot verify hard-link isolation");
                    }
                }
            }
        }
        return target;
    }

    boolean claudeTool(String name, JsonNode input) {
        try {
            if (!input.isObject()) return false;
            switch (name) {
                case "Read" -> { Path file = path(text(input, "file_path"), false); if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 65536) return false; }
                case "Edit", "Write" -> path(text(input, "file_path"), true);
                case "Grep" -> { Path file = path(text(input, "path"), false); if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 65536) return false; }
                default -> { return false; }
            }
            return true;
        } catch (IOException | RuntimeException invalid) { return false; }
    }

    static String text(JsonNode object, String name) {
        JsonNode node = object.path(name);
        return node.isTextual() ? node.textValue() : null;
    }
}
