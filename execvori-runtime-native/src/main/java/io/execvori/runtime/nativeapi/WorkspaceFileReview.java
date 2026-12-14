package io.execvori.runtime.nativeapi;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Bounded local operator preview and conditional existing-file save using the secure native file boundary. */
public final class WorkspaceFileReview {
    public static final int MAX_TEXT_BYTES = 256 * 1024;
    public static final int MAX_DIRECTORY_SCAN = 2048;

    private WorkspaceFileReview() { }

    public record Entry(String name, String type) { }
    public record Directory(String path, List<Entry> entries, boolean truncated, String revision, boolean empty, boolean manageable, boolean nativeDirectoryOperations) {
        public Directory { entries = List.copyOf(entries); }
    }
    public record Text(String path, boolean present, long bytes, long modified, String mode, String content,
                       String revision, boolean editable) { }
    public record Save(boolean saved, Text file) { }
    public record Mutation(String operation, String path) { }

    public static boolean allowsFile(String relative) {
        try { NativeWorkspace.validatePath(relative, false, false); return true; }
        catch (IOException | RuntimeException rejected) { return false; }
    }

    public static boolean allowsMutation(String relative) {
        try { NativeWorkspace.validatePath(relative, true, false); return true; }
        catch (IOException | RuntimeException rejected) { return false; }
    }

    public static Directory list(Path workspace, String path) throws IOException {
        var files = new NativeWorkspace(workspace, MAX_TEXT_BYTES);
        var before = files.folderState(path);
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
        var after = files.folderState(path);
        if (!before.revision().equals(after.revision())) throw new IOException("Directory changed during inspection");
        boolean manageable;
        try { NativeWorkspace.validatePath(path, true, true); manageable = true; }
        catch (IOException unsupported) { manageable = false; }
        return new Directory(path, result, truncated, after.revision(), after.empty(), manageable, manageable && PosixDirectoryOperations.supported());
    }

    public static Text read(Path workspace, String path, boolean allowMissing) throws IOException {
        var files = new NativeWorkspace(workspace, MAX_TEXT_BYTES);
        var value = allowMissing ? files.optionalSnapshot(path) : files.snapshot(path, false);
        files.checkRoot();
        if (value == null) return new Text(path, false, 0, 0, "", "", "", false);
        return text(workspace, value);
    }

    /** Never creates a path or silently overwrites a revision that the operator has not read. */
    public static Save save(Path workspace, String path, String expectedRevision, String content) throws IOException {
        NativeWorkspace.validatePath(path, true, false);
        if (NativeWorkspace.utf8(content).length > MAX_TEXT_BYTES)
            throw new IllegalArgumentException("Text exceeds the 256 KiB edit limit");
        if (expectedRevision == null || !expectedRevision.matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("A current file revision is required");
        var files = new NativeWorkspace(workspace, MAX_TEXT_BYTES);
        var value = files.optionalSnapshot(path);
        if (value == null || !revision(workspace, value).equals(expectedRevision))
            return new Save(false, null);
        if (value.content().equals(content)) return new Save(true, text(workspace, value));
        if (!files.replaceExisting(value, content)) return new Save(false, null);
        var saved = files.snapshot(path, false);
        files.checkRoot();
        if (!saved.content().equals(content))
            throw new IOException("Saved file no longer matches the requested content; inspect it before retrying");
        return new Save(true, text(workspace, saved));
    }

    public static Mutation create(Path workspace, String directory, String directoryRevision, String name) throws IOException {
        requireRevision(directoryRevision);
        var files = new NativeWorkspace(workspace, MAX_TEXT_BYTES);
        try { return new Mutation("create", files.createText(directory, directoryRevision, name, "", null)); }
        catch (NativeWorkspace.RevisionChanged changed) { return null; }
    }

    public static Mutation copy(Path workspace, String directory, String directoryRevision, String name,
                                String source, String sourceRevision) throws IOException {
        requireRevision(directoryRevision);
        requireRevision(sourceRevision);
        var files = new NativeWorkspace(workspace, MAX_TEXT_BYTES);
        var value = files.optionalSnapshot(source);
        if (value == null || !revision(workspace, value).equals(sourceRevision)) return null;
        try { return new Mutation("copy", files.createText(directory, directoryRevision, name, value.content(), value)); }
        catch (NativeWorkspace.RevisionChanged changed) { return null; }
    }

    public static Mutation deleteFile(Path workspace, String path, String expectedRevision) throws IOException {
        requireRevision(expectedRevision);
        NativeWorkspace.validatePath(path, true, false);
        var files = new NativeWorkspace(workspace, MAX_TEXT_BYTES);
        var value = files.optionalSnapshot(path);
        if (value == null || !revision(workspace, value).equals(expectedRevision) || !files.deleteReviewedText(value))
            return null;
        return new Mutation("delete-file", path);
    }

    public static Mutation deleteDirectory(Path workspace, String path, String expectedRevision) throws IOException {
        requireRevision(expectedRevision);
        var files = new NativeWorkspace(workspace, MAX_TEXT_BYTES);
        if (!files.deleteEmptyFolder(path, expectedRevision)) return null;
        return new Mutation("delete-directory", path);
    }

    public static Mutation createDirectory(Path workspace, String directory, String directoryRevision, String name) throws IOException {
        requireRevision(directoryRevision);
        var files = new NativeWorkspace(workspace, MAX_TEXT_BYTES);
        try { return new Mutation("create-directory", files.createFolder(directory, directoryRevision, name)); }
        catch (NativeWorkspace.RevisionChanged changed) { return null; }
    }

    public static Mutation renameFile(Path workspace, String path, String expectedRevision, String name) throws IOException {
        requireRevision(expectedRevision);
        NativeWorkspace.validatePath(path, true, false);
        var files = new NativeWorkspace(workspace, MAX_TEXT_BYTES);
        var value = files.optionalSnapshot(path);
        if (value == null || !revision(workspace, value).equals(expectedRevision)) return null;
        try { return new Mutation("rename-file", files.renameReviewedText(value, name)); }
        catch (NativeWorkspace.RevisionChanged changed) { return null; }
    }

    public static Mutation renameDirectory(Path workspace, String path, String expectedRevision, String name) throws IOException {
        requireRevision(expectedRevision);
        var files = new NativeWorkspace(workspace, MAX_TEXT_BYTES);
        try { return new Mutation("rename-directory", files.renameEmptyFolder(path, expectedRevision, name)); }
        catch (NativeWorkspace.RevisionChanged changed) { return null; }
    }

    private static void requireRevision(String value) {
        if (value == null || !value.matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("A current file or directory revision is required");
    }

    private static Text text(Path workspace, NativeWorkspace.Snapshot value) {
        String mode = value.permissions().contains(java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE) ? "100755" : "100644";
        boolean editable;
        try { NativeWorkspace.validatePath(value.relative(), true, false); editable = true; }
        catch (IOException unsupported) { editable = false; }
        return new Text(value.relative(), true, value.size(), value.modified(), mode, value.content(),
                revision(workspace, value), editable);
    }

    private static String revision(Path workspace, NativeWorkspace.Snapshot value) {
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            var rootIdentity = java.nio.file.Files.readAttributes(workspace,
                    java.nio.file.attribute.BasicFileAttributes.class, java.nio.file.LinkOption.NOFOLLOW_LINKS);
            for (String field : List.of(workspace.toString(), String.valueOf(rootIdentity.fileKey()),
                    value.relative(), String.valueOf(value.fileKey()), String.valueOf(value.parentKey()),
                    Long.toString(value.size()), Long.toString(value.modified()),
                    java.nio.file.attribute.PosixFilePermissions.toString(value.permissions()), value.content())) {
                byte[] bytes = field.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());
                digest.update(bytes);
            }
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        } catch (IOException changed) {
            throw new IllegalArgumentException("The workspace identity could not be verified");
        }
    }
}
