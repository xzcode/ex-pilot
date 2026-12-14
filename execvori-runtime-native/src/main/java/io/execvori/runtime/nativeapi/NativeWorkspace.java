package io.execvori.runtime.nativeapi;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** File operations are anchored to opened directories; no link or metadata traversal is offered. */
final class NativeWorkspace {
    private static final Set<String> PROTECTED = Set.of(".git", ".claude", ".opencode", ".agents", ".execvori",
            ".ssh", ".aws", ".azure", ".gnupg", ".config", ".npmrc", ".netrc", ".pypirc", ".mcp.json",
            "opencode.json", "opencode.jsonc");
    private static final Set<String> INSTRUCTIONS = Set.of("agents.md", "claude.md", "claude.local.md");
    private final Path root;
    private final Object rootKey;
    private final int maximum;

    NativeWorkspace(Path root, int maximum) throws IOException {
        assertSupported(root);
        this.root = root;
        this.rootKey = attributes(root).fileKey();
        this.maximum = maximum;
    }

    static void assertSupported(Path root) throws IOException {
        if (root == null || !root.isAbsolute() || !root.equals(root.normalize())
                || !root.equals(root.toRealPath()) || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                || !root.getFileSystem().supportedFileAttributeViews().contains("unix")
                || attributes(root).fileKey() == null)
            throw new IOException("Native file tools require a canonical directory with verifiable POSIX file identities");
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(root)) {
            if (!(stream instanceof SecureDirectoryStream<?>))
                throw new IOException("Native file tools require secure relative directory access");
        }
    }

    void checkRoot() throws IOException {
        if (!root.equals(root.toRealPath()) || !Objects.equals(rootKey, attributes(root).fileKey()))
            throw new IOException("The authorized workspace identity changed");
    }

    Path root() { return root; }

    static void validatePath(String supplied, boolean write, boolean rootAllowed) throws IOException {
        relative(supplied, write, rootAllowed);
    }

    Snapshot snapshot(String supplied, boolean write) throws IOException {
        Path relative = relative(supplied, write, false);
        try (Directory parent = directory(relative.getParent())) { return snapshot(parent, relative, write); }
    }

    /** Read an absent path as absent, not as writable; all existing-file read checks remain. */
    Snapshot optionalSnapshot(String supplied) throws IOException {
        Path relative = relative(supplied, false, false);
        Directory parent;
        try { parent = directory(relative.getParent()); }
        catch (java.nio.file.NoSuchFileException absent) { checkRoot(); return null; }
        try (parent) {
            Snapshot value = snapshot(parent, relative, false, true);
            return value.exists() ? value : null;
        }
    }

    boolean write(Snapshot expected, String content) throws IOException {
        return write(expected, content, false);
    }

    /** Existing ordinary operator file only; leave the native Agent write contract unchanged. */
    boolean replaceExisting(Snapshot expected, String content) throws IOException {
        if (!expected.exists()) return false;
        return write(expected, content, true);
    }

    private boolean write(Snapshot expected, String content, boolean operatorEdit) throws IOException {
        byte[] bytes = utf8(content);
        if (bytes.length > maximum) throw new IOException("File content exceeds the configured byte limit");
        Path relative = relative(expected.relative(), true, false);
        try (Directory parent = directory(relative.getParent())) {
            Snapshot current = snapshot(parent, relative, true);
            if (!expected.equals(current)) return false;
            PosixFileAttributeView originalView = null;
            java.nio.file.attribute.PosixFileAttributes original = null;
            if (operatorEdit) {
                if (!current.exists() || !Files.isWritable(root.resolve(relative)))
                    throw new IOException("Existing writable text file required");
                originalView = parent.stream.getFileAttributeView(relative.getFileName(), PosixFileAttributeView.class,
                        LinkOption.NOFOLLOW_LINKS);
                original = originalView.readAttributes();
                requireOrdinaryEditMode(relative);
            }
            Path temporary = Path.of(".execvori-native-" + UUID.randomUUID() + ".tmp");
            boolean temporaryExists = false;
            try {
                Set<PosixFilePermission> permissions = expected.exists() ? expected.permissions()
                        : PosixFilePermissions.fromString("rw-------");
                try (SeekableByteChannel channel = parent.stream.newByteChannel(temporary,
                        Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
                        PosixFilePermissions.asFileAttribute(permissions))) {
                    temporaryExists = true;
                    ByteBuffer input = ByteBuffer.wrap(bytes);
                    while (input.hasRemaining()) channel.write(input);
                }
                if (operatorEdit) {
                    var replacement = parent.stream.getFileAttributeView(temporary, PosixFileAttributeView.class,
                            LinkOption.NOFOLLOW_LINKS);
                    // File creation is subject to umask. Restore the exact ordinary mode.
                    replacement.setPermissions(expected.permissions());
                    var attributes = replacement.readAttributes();
                    if (!attributes.owner().equals(original.owner()) || !attributes.group().equals(original.group())
                            || !attributes.permissions().equals(expected.permissions()))
                        throw new IOException("Replacement cannot preserve ordinary file ownership and mode");
                }
                checkRoot();
                // An approval is consumed only for this exact parent identity and file snapshot.
                if (!expected.equals(snapshot(parent, relative, true))) return false;
                if (operatorEdit) {
                    requireOrdinaryEditMode(relative);
                    var attributes = originalView.readAttributes();
                    if (!attributes.owner().equals(original.owner()) || !attributes.group().equals(original.group())
                            || !Files.isWritable(root.resolve(relative))) return false;
                }
                parent.stream.move(temporary, parent.stream, relative.getFileName());
                temporaryExists = false;
                return true;
            } finally {
                if (temporaryExists) parent.stream.deleteFile(temporary);
            }
        }
    }

    private void requireOrdinaryEditMode(Path relative) throws IOException {
        // Do not replace setuid/setgid/sticky files or known extended attributes.
        Path file = root.resolve(relative);
        int mode = ((Number) Files.getAttribute(file, "unix:mode", LinkOption.NOFOLLOW_LINKS)).intValue();
        if ((mode & 07000) != 0) throw new IOException("Special permission bits are unsupported");
        var extended = Files.getFileAttributeView(file, java.nio.file.attribute.UserDefinedFileAttributeView.class,
                LinkOption.NOFOLLOW_LINKS);
        if (extended != null && !extended.list().isEmpty())
            throw new IOException("Files with extended attributes are unsupported for replacement");
        var acl = Files.getFileAttributeView(file, java.nio.file.attribute.AclFileAttributeView.class,
                LinkOption.NOFOLLOW_LINKS);
        if (acl != null && !acl.getAcl().isEmpty())
            throw new IOException("Files with explicit ACLs are unsupported for replacement");
    }

    static final class RevisionChanged extends IOException { }
    record FolderState(String revision, boolean empty) { }

    FolderState folderState(String supplied) throws IOException {
        Path relative = relative(supplied, false, true);
        try (Directory opened = directory(relative)) {
            String revision = folderRevision(supplied, relative, opened);
            boolean empty = !opened.stream.iterator().hasNext();
            checkParent(relative, opened.key);
            return new FolderState(revision, empty);
        }
    }

    private String folderRevision(String supplied, Path relative, Directory opened) throws IOException {
        checkParent(relative, opened.key);
        var attributes = opened.stream.getFileAttributeView(BasicFileAttributeView.class).readAttributes();
        if (!attributes.isDirectory() || !Objects.equals(opened.key, attributes.fileKey()))
            throw new IOException("The selected directory identity changed");
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            for (String field : List.of("folder", root.toString(), String.valueOf(rootKey),
                    supplied, String.valueOf(opened.key), attributes.creationTime().toString())) {
                byte[] bytes = field.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
                digest.update(bytes);
            }
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    // CREATE_NEW is descriptor-relative and refuses an existing file, directory or link.
    // On a write/verification failure do not remove an uncertain destination.
    String createText(String supplied, String expectedDirectory, String name, String content, Snapshot copySource) throws IOException {
        Path parentPath = relative(supplied, true, true);
        String path = supplied.equals(".") ? name : supplied + "/" + name;
        Path target = relative(path, true, false);
        if (name.indexOf('/') >= 0 || !Objects.equals(parentPath, target.getParent()))
            throw new IOException("Provide a single new file name in the selected directory");
        byte[] bytes = utf8(content);
        if (bytes.length > maximum) throw new IOException("File content exceeds the configured byte limit");
        try (Directory parent = directory(parentPath)) {
            if (!folderRevision(supplied, parentPath, parent).equals(expectedDirectory))
                throw new RevisionChanged();
            if (copySource != null) {
                Path source = relative(copySource.relative(), false, false);
                if (!Objects.equals(parentPath, source.getParent()) ||
                        !copySource.equals(snapshot(parent, source, false)))
                    throw new RevisionChanged();
            }
            checkParent(parentPath, parent.key);
            try (SeekableByteChannel channel = parent.stream.newByteChannel(target.getFileName(),
                    Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
            }
            Snapshot created = snapshot(parent, target, false);
            if (!created.content().equals(content))
                throw new IOException("New file could not be verified; inspect the directory before retrying");
            checkParent(parentPath, parent.key);
            return path;
        }
    }

    boolean deleteReviewedText(Snapshot expected) throws IOException {
        if (!expected.exists()) return false;
        Path relative = relative(expected.relative(), true, false);
        try (Directory parent = directory(relative.getParent())) {
            if (!expected.equals(snapshot(parent, relative, true, true))) return false;
            requireOrdinaryEditMode(relative);
            checkParent(relative.getParent(), parent.key);
            if (!expected.equals(snapshot(parent, relative, true, true))) return false;
            parent.stream.deleteFile(relative.getFileName());
            checkParent(relative.getParent(), parent.key);
            return true;
        }
    }

    boolean deleteEmptyFolder(String supplied, String expectedRevision) throws IOException {
        Path relative = relative(supplied, true, false); // never remove the workspace root
        try (Directory parent = directory(relative.getParent()); Directory opened = directory(relative)) {
            if (!folderRevision(supplied, relative, opened).equals(expectedRevision)) return false;
            if (opened.stream.iterator().hasNext()) return false; // includes hidden/protected entries
            checkParent(relative.getParent(), parent.key);
            checkParent(relative, opened.key);
            var actual = parent.stream.getFileAttributeView(relative.getFileName(), BasicFileAttributeView.class,
                    LinkOption.NOFOLLOW_LINKS).readAttributes();
            if (!actual.isDirectory() || actual.isSymbolicLink() || !Objects.equals(actual.fileKey(), opened.key)) return false;
            // deleteDirectory is non-recursive and itself rejects a nonempty directory.
            parent.stream.deleteDirectory(relative.getFileName());
            checkParent(relative.getParent(), parent.key);
            return true;
        }
    }

    private Path nativeParent(Path relative) { return relative == null ? root : root.resolve(relative); }

    private Path newChild(String supplied, String name) throws IOException {
        Path parent = relative(supplied, true, true);
        Path target = relative(supplied.equals(".") ? name : supplied + "/" + name, true, false);
        if (name.indexOf('/') >= 0 || !Objects.equals(parent, target.getParent()))
            throw new IOException("Choose a single new entry name");
        return target;
    }

    String createFolder(String supplied, String expectedDirectory, String name) throws IOException {
        Path target = newChild(supplied, name);
        Path parentPath = target.getParent();
        try (Directory parent = directory(parentPath);
             PosixDirectoryOperations operations = PosixDirectoryOperations.open(nativeParent(parentPath), parent.key)) {
            if (!folderRevision(supplied, parentPath, parent).equals(expectedDirectory)) throw new RevisionChanged();
            operations.verify(nativeParent(parentPath), parent.key);
            checkParent(parentPath, parent.key);
            operations.mkdir(name);
            try (Directory created = directory(target)) {
                if (created.stream.iterator().hasNext())
                    throw new IOException("New folder is no longer empty; refresh before retrying");
                checkParent(target, created.key);
            }
            checkParent(parentPath, parent.key);
            return target.toString().replace('\\', '/');
        }
    }

    String renameReviewedText(Snapshot expected, String name) throws IOException {
        Path source = relative(expected.relative(), true, false);
        Path parentPath = source.getParent();
        String parentName = parentPath == null ? "." : parentPath.toString().replace('\\', '/');
        Path target = newChild(parentName, name);
        if (source.equals(target) || !expected.exists()) throw new IOException("A distinct destination is required");
        try (Directory parent = directory(parentPath);
             PosixDirectoryOperations operations = PosixDirectoryOperations.open(nativeParent(parentPath), parent.key)) {
            if (!expected.equals(snapshot(parent, source, true, true))) throw new RevisionChanged();
            requireOrdinaryEditMode(source);
            operations.verify(nativeParent(parentPath), parent.key);
            if (!expected.equals(snapshot(parent, source, true, true))) throw new RevisionChanged();
            operations.renameExclusive(source.getFileName().toString(), name);
            Snapshot moved = snapshot(parent, target, true);
            if (!Objects.equals(expected.fileKey(), moved.fileKey()) || !expected.content().equals(moved.content())
                    || !expected.permissions().equals(moved.permissions()) || snapshot(parent, source, true, true).exists())
                throw new IOException("Rename outcome changed; inspect both names before retrying");
            checkParent(parentPath, parent.key);
            return moved.relative();
        }
    }

    String renameEmptyFolder(String supplied, String expectedRevision, String name) throws IOException {
        Path source = relative(supplied, true, false);
        Path parentPath = source.getParent();
        String parentName = parentPath == null ? "." : parentPath.toString().replace('\\', '/');
        Path target = newChild(parentName, name);
        if (source.equals(target)) throw new IOException("A distinct destination is required");
        try (Directory parent = directory(parentPath); Directory opened = directory(source);
             PosixDirectoryOperations operations = PosixDirectoryOperations.open(nativeParent(parentPath), parent.key)) {
            if (!folderRevision(supplied, source, opened).equals(expectedRevision) || opened.stream.iterator().hasNext())
                throw new RevisionChanged();
            operations.verify(nativeParent(parentPath), parent.key);
            checkParent(source, opened.key);
            var actual = parent.stream.getFileAttributeView(source.getFileName(), BasicFileAttributeView.class,
                    LinkOption.NOFOLLOW_LINKS).readAttributes();
            if (!actual.isDirectory() || !Objects.equals(actual.fileKey(), opened.key)) throw new RevisionChanged();
            operations.renameExclusive(source.getFileName().toString(), name);
            try (Directory moved = directory(target)) {
                if (!Objects.equals(moved.key, opened.key) || moved.stream.iterator().hasNext()
                        || !Files.notExists(root.resolve(source), LinkOption.NOFOLLOW_LINKS))
                    throw new IOException("Folder rename outcome changed; inspect both names");
                checkParent(target, moved.key);
            }
            checkParent(parentPath, parent.key);
            return target.toString().replace('\\', '/');
        }
    }

    List<Entry> list(String supplied, int limit) throws IOException {
        Path relative = relative(supplied, false, true);
        List<Entry> entries = new ArrayList<>();
        try (Directory directory = directory(relative)) {
            int scanned = 0;
            for (Path item : directory.stream) {
                if (scanned++ >= limit) { entries.add(new Entry("", "truncated")); break; }
                Path name = item.getFileName();
                Path child = relative == null ? name : relative.resolve(name);
                try {
                    relative(child.toString().replace('\\', '/'), false, false);
                    BasicFileAttributes attributes = directory.stream.getFileAttributeView(name, BasicFileAttributeView.class,
                            LinkOption.NOFOLLOW_LINKS).readAttributes();
                    if (attributes.isSymbolicLink() || attributes.fileKey() == null) continue;
                    if (attributes.isRegularFile()) verifySingleLink(root.resolve(child), attributes);
                    if (attributes.isRegularFile() || attributes.isDirectory())
                        entries.add(new Entry(name.toString(), attributes.isDirectory() ? "directory" : "file"));
                } catch (IOException invalid) { /* Omit inaccessible, protected and unverifiable entries. */ }
            }
            checkParent(relative, directory.key);
        }
        entries.sort(java.util.Comparator.comparing(Entry::name));
        return List.copyOf(entries);
    }

    private Snapshot snapshot(Directory parent, Path relative, boolean write) throws IOException {
        return snapshot(parent, relative, write, write);
    }

    private Snapshot snapshot(Directory parent, Path relative, boolean write, boolean allowMissing) throws IOException {
        checkParent(relative.getParent(), parent.key);
        Path name = relative.getFileName();
        BasicFileAttributes initial;
        try { initial = parent.stream.getFileAttributeView(name, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS).readAttributes(); }
        catch (java.nio.file.NoSuchFileException absent) {
            if (!allowMissing) throw new IOException("The requested file does not exist");
            checkParent(relative.getParent(), parent.key);
            return new Snapshot(relative.toString().replace('\\', '/'), false, "", null, 0, 0, parent.key, Set.of());
        }
        if (!initial.isRegularFile() || initial.isSymbolicLink() || initial.fileKey() == null || initial.size() > maximum)
            throw new IOException("Only bounded regular UTF-8 files are supported");
        verifySingleLink(root.resolve(relative), initial);
        byte[] bytes;
        try (SeekableByteChannel channel = parent.stream.newByteChannel(name,
                Set.<OpenOption>of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) {
            ByteBuffer buffer = ByteBuffer.allocate(maximum + 1);
            while (buffer.hasRemaining() && channel.read(buffer) != -1) { }
            if (buffer.position() > maximum) throw new IOException("The file exceeds the configured byte limit");
            bytes = java.util.Arrays.copyOf(buffer.array(), buffer.position());
        }
        BasicFileAttributes after = parent.stream.getFileAttributeView(name, BasicFileAttributeView.class,
                LinkOption.NOFOLLOW_LINKS).readAttributes();
        if (!same(initial, after)) throw new IOException("The file changed while it was read");
        verifySingleLink(root.resolve(relative), after);
        checkRoot();
        String content;
        try { content = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString(); }
        catch (CharacterCodingException invalid) { throw new IOException("The requested file is not UTF-8 text"); }
        if (content.indexOf('\0') >= 0) throw new IOException("Binary files are unsupported");
        Set<PosixFilePermission> permissions = Set.copyOf(parent.stream.getFileAttributeView(name,
                PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS).readAttributes().permissions());
        return new Snapshot(relative.toString().replace('\\', '/'), true, content, after.fileKey(),
                after.size(), after.lastModifiedTime().toMillis(), parent.key, permissions);
    }

    private void verifySingleLink(Path path, BasicFileAttributes expected) throws IOException {
        if (!Objects.equals(expected.fileKey(), attributes(path).fileKey())
                || ((Number) Files.getAttribute(path, "unix:nlink", LinkOption.NOFOLLOW_LINKS)).longValue() != 1)
            throw new IOException("Hard-linked or changed file identities are unsupported");
    }

    private Directory directory(Path relative) throws IOException {
        checkRoot();
        List<SecureDirectoryStream<Path>> opened = new ArrayList<>();
        try {
            DirectoryStream<Path> initial = Files.newDirectoryStream(root);
            if (!(initial instanceof SecureDirectoryStream<Path> secure)) {
                initial.close(); throw new IOException("Secure directory access is unavailable");
            }
            opened.add(secure);
            if (!Objects.equals(rootKey, secure.getFileAttributeView(BasicFileAttributeView.class).readAttributes().fileKey()))
                throw new IOException("The authorized workspace identity changed while opening it");
            Object key = rootKey;
            if (relative != null) for (Path part : relative) {
                BasicFileAttributes attributes = secure.getFileAttributeView(part, BasicFileAttributeView.class,
                        LinkOption.NOFOLLOW_LINKS).readAttributes();
                if (!attributes.isDirectory() || attributes.isSymbolicLink() || attributes.fileKey() == null)
                    throw new IOException("File parents must be existing regular directories");
                secure = secure.newDirectoryStream(part, LinkOption.NOFOLLOW_LINKS);
                opened.add(secure);
                key = attributes.fileKey();
                Object openedKey = secure.getFileAttributeView(BasicFileAttributeView.class).readAttributes().fileKey();
                if (!Objects.equals(key, openedKey)) throw new IOException("The parent directory identity changed");
            }
            return new Directory(secure, opened, key);
        } catch (IOException | RuntimeException failure) {
            for (int index = opened.size() - 1; index >= 0; index--) try { opened.get(index).close(); } catch (IOException ignored) { }
            throw failure;
        }
    }

    private void checkParent(Path relative, Object expected) throws IOException {
        checkRoot();
        Path path = relative == null ? root : root.resolve(relative);
        if (!path.equals(path.toRealPath()) || !Objects.equals(expected, attributes(path).fileKey()))
            throw new IOException("The parent directory identity changed");
    }

    private static Path relative(String supplied, boolean write, boolean rootAllowed) throws IOException {
        if (rootAllowed && ".".equals(supplied)) return null;
        if (supplied == null || supplied.isBlank() || supplied.length() > 4096 || supplied.startsWith("/")
                || supplied.startsWith("~") || supplied.startsWith("$") || supplied.indexOf('\\') >= 0
                || supplied.chars().anyMatch(character -> character < 32 || character == 127))
            throw new IOException("A portable workspace-relative path is required");
        for (String component : supplied.split("/", -1)) {
            String name = component.toLowerCase(Locale.ROOT);
            if (name.isBlank() || name.equals(".") || name.equals("..") || name.endsWith(".") || name.endsWith(" ")
                    || name.indexOf(':') >= 0 || PROTECTED.contains(name) || name.startsWith(".env")
                    || name.startsWith(".execvori-") || write && INSTRUCTIONS.contains(name))
                throw new IOException("The path reaches unsupported workspace metadata or aliases");
        }
        try { return Path.of(supplied); }
        catch (java.nio.file.InvalidPathException invalid) { throw new IOException("Invalid workspace-relative path"); }
    }

    static byte[] utf8(String content) throws IOException {
        if (content.indexOf('\0') >= 0) throw new IOException("Binary content is unsupported");
        try {
            ByteBuffer encoded = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(content));
            byte[] result = new byte[encoded.remaining()]; encoded.get(result); return result;
        } catch (CharacterCodingException invalid) { throw new IOException("File content must be valid UTF-8 text"); }
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    }
    private static boolean same(BasicFileAttributes left, BasicFileAttributes right) {
        return right.isRegularFile() && !right.isSymbolicLink() && Objects.equals(left.fileKey(), right.fileKey())
                && left.size() == right.size() && left.lastModifiedTime().equals(right.lastModifiedTime());
    }
    record Snapshot(String relative, boolean exists, String content, Object fileKey, long size,
                    long modified, Object parentKey, Set<PosixFilePermission> permissions) { }
    record Entry(String name, String type) { }
    private record Directory(SecureDirectoryStream<Path> stream, List<SecureDirectoryStream<Path>> opened, Object key)
            implements AutoCloseable {
        @Override public void close() throws IOException {
            IOException failure = null;
            for (int index = opened.size() - 1; index >= 0; index--) try { opened.get(index).close(); }
            catch (IOException problem) { if (failure == null) failure = problem; else failure.addSuppressed(problem); }
            if (failure != null) throw failure;
        }
    }
}
