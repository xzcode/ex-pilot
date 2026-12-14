package io.execvori.runtime.nativeapi;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Bounded local operator preview using the existing secure native file boundary. No writes. */
public final class WorkspaceFileReview {
    public static final int MAX_TEXT_BYTES = 256 * 1024;
    public static final int MAX_DIRECTORY_SCAN = 2048;

    private WorkspaceFileReview() { }

    public record Entry(String name, String type) { }
    public record Directory(String path, List<Entry> entries, boolean truncated) {
        public Directory { entries = List.copyOf(entries); }
    }
    public record Text(String path, boolean present, long bytes, long modified, String mode, String content) { }

    public static boolean allowsFile(String relative) {
        try { NativeWorkspace.validatePath(relative, false, false); return true; }
        catch (IOException | RuntimeException rejected) { return false; }
    }

    public static Directory list(Path workspace, String path) throws IOException {
        var files = new NativeWorkspace(workspace, MAX_TEXT_BYTES);
        var observed = files.list(path, MAX_DIRECTORY_SCAN);
        List<Entry> result = new ArrayList<>();
        boolean truncated = false;
        for (var entry : observed) {
            if (entry.type().equals("truncated")) { truncated = true; continue; }
            String child = path.equals(".") ? entry.name() : path + "/" + entry.name();
            if (allowsFile(child)) result.add(new Entry(entry.name(), entry.type()));
        }
        result.sort(Comparator.comparing((Entry entry) -> !entry.type().equals("directory"))
                .thenComparing(Entry::name, String.CASE_INSENSITIVE_ORDER).thenComparing(Entry::name));
        files.checkRoot();
        return new Directory(path, result, truncated);
    }

    public static Text read(Path workspace, String path, boolean allowMissing) throws IOException {
        var files = new NativeWorkspace(workspace, MAX_TEXT_BYTES);
        var value = allowMissing ? files.optionalSnapshot(path) : files.snapshot(path, false);
        files.checkRoot();
        if (value == null) return new Text(path, false, 0, 0, "", "");
        String mode = value.permissions().contains(java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE) ? "100755" : "100644";
        return new Text(value.relative(), true, value.size(), value.modified(), mode, value.content());
    }
}
