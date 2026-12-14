package io.execvori.control;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Bounded read-only Git evidence for independently authorized local worktrees.
 * A snapshot is observed evidence, not an atomic filesystem transaction or a merge verdict.
 */
public final class WorkflowGitEvidence {
    private static final int MAX_GIT_BYTES = 4 * 1024 * 1024;
    private static final int MAX_PATHS = 4096;
    private static final long MAX_FILE_BYTES = 32L * 1024 * 1024;
    private static final long MAX_TOTAL_BYTES = 128L * 1024 * 1024;
    private static final List<String> INTERRUPTED = List.of("MERGE_HEAD", "CHERRY_PICK_HEAD", "REVERT_HEAD",
            "rebase-apply", "rebase-merge", "sequencer", "BISECT_LOG");

    private WorkflowGitEvidence() { }

    public record ChangedPath(String path, String kind, long bytes, String sha256, String mode) { }

    public record Snapshot(String workspace, String commonDirectory, String gitDirectory, String baseCommit,
                           String headCommit, String branch, String identity, boolean caseInsensitive, List<ChangedPath> changes,
                           List<String> ignoredPaths, String indexAndStatusSha256, String sha256) {
        public Snapshot {
            changes = List.copyOf(changes);
            ignoredPaths = List.copyOf(ignoredPaths);
        }
    }

    public record Overlap(String firstNode, String firstPath, String secondNode, String secondPath) { }

    /** Requires a clean exact base, including no ignored files; returns the shared Git identity. */
    public static String requireCleanBase(Path workspace, String expectedBaseCommit) {
        Inspection git = new Inspection(workspace, expectedBaseCommit, System.nanoTime() + TimeUnit.SECONDS.toNanos(30));
        git.requireSafeReadConfiguration();
        Identity identity = git.identity();
        git.requireOrdinaryIndex();
        if (!identity.head().equals(expectedBaseCommit)) {
            throw conflict("Every workflow checkout must still be at its recorded base commit before submission");
        }
        if (!git.text("status", "--porcelain=v1", "-z", "--untracked-files=all", "--ignored=matching").isEmpty()) {
            throw conflict("Workflow submission requires clean checkouts, including untracked and ignored files");
        }
        if (!identity.equals(git.identity())) throw conflict("The workflow repository changed while its base was inspected");
        return identity.commonDirectory();
    }

    public static Snapshot snapshot(Path workspace, String baseCommit) {
        return snapshot(workspace, baseCommit, System.nanoTime() + TimeUnit.SECONDS.toNanos(30));
    }

    static Snapshot snapshot(Path workspace, String baseCommit, long deadlineNanos) {
        Inspection git = new Inspection(workspace, baseCommit, deadlineNanos);
        git.requireSafeReadConfiguration();
        Identity before = git.identity();
        String index = git.requireOrdinaryIndex();
        String status = git.text("status", "--porcelain=v1", "-z", "--untracked-files=all", "--ignored=matching");
        String raw = git.text("diff", "--raw", "-z", "--no-renames", "--no-ext-diff", "--no-textconv", baseCommit, "--");
        var paths = new TreeSet<>(git.paths("diff", "--name-only", "-z", "--no-renames", "--no-ext-diff", "--no-textconv", baseCommit, "--"));
        // A staged change can coexist with working-tree bytes restored to the base. The
        // combined worktree diff then omits it, but the index still owns that path for review.
        paths.addAll(git.paths("diff", "--cached", "--name-only", "-z", "--no-renames", "--no-ext-diff", "--no-textconv", baseCommit, "--"));
        paths.addAll(git.paths("ls-files", "--others", "--exclude-standard", "-z"));
        if (paths.size() > MAX_PATHS) throw conflict("Workflow evidence exceeds its 4096 changed-path limit");
        List<String> ignored = git.paths("ls-files", "--others", "--ignored", "--exclude-standard", "-z");
        if (ignored.size() > MAX_PATHS) throw conflict("Workflow evidence exceeds its 4096 ignored-path inventory limit");
        List<ChangedPath> changes = new ArrayList<>();
        long consumed = 0;
        for (String path : paths) {
            git.requireTime();
            ChangedPath change = snapshotPath(git.workspace, path, MAX_TOTAL_BYTES - consumed);
            consumed += change.bytes();
            changes.add(change);
        }
        Identity after = git.identity();
        String afterIndex = git.requireOrdinaryIndex();
        String afterStatus = git.text("status", "--porcelain=v1", "-z", "--untracked-files=all", "--ignored=matching");
        if (!before.equals(after) || !index.equals(afterIndex) || !status.equals(afterStatus)) {
            throw conflict("The workflow checkout changed while evidence was captured; inspect it and capture again");
        }
        String indexDigest = digest(index + "\0" + status + "\0" + raw);
        String fingerprint = fingerprint(before, baseCommit, changes, ignored, indexDigest);
        return new Snapshot(git.workspace.toString(), before.commonDirectory(), before.gitDirectory(), baseCommit,
                before.head(), before.branch(), before.identity(), before.caseInsensitive(), changes, ignored, indexDigest, fingerprint);
    }

    /** Current local Git observations for the file-review UI, independent of workflow state. */
    public record ReviewChange(String path, String index, String working) { }
    public record ReviewChanges(String head, List<ReviewChange> changes) {
        public ReviewChanges { changes = List.copyOf(changes); }
    }
    public record ReviewRevision(boolean present, String mode, String content) { }
    public record ReviewFile(String head, ReviewRevision committed, ReviewRevision staged) { }

    public static ReviewChanges reviewChanges(Path workspace) {
        Inspection git = reviewInspection(workspace);
        ReviewIdentity before = git.reviewIdentity();
        String status = git.text("status", "--porcelain=v1", "-z", "--untracked-files=all",
                "--no-renames", "--ignore-submodules=all");
        List<ReviewChange> result = new ArrayList<>();
        for (String entry : zeroSeparated(status)) {
            if (entry.length() < 4 || entry.charAt(2) != ' ')
                throw conflict("Git returned an unsupported status entry");
            String path = entry.substring(3);
            // Status names are observations only; the controller applies the file-review path policy.
            result.add(new ReviewChange(path, entry.substring(0, 1), entry.substring(1, 2)));
            if (result.size() > MAX_PATHS) throw conflict("Git review exceeds its 4096 changed-path limit");
        }
        if (!before.equals(git.reviewIdentity()))
            throw conflict("Repository identity or HEAD changed during status review; refresh");
        return new ReviewChanges(before.head(), result);
    }

    public static ReviewFile reviewFile(Path workspace, String path, int maximumBytes) {
        requireRelativePath(path);
        if (maximumBytes < 1 || maximumBytes > 256 * 1024) throw conflict("Invalid Git review byte bound");
        Inspection git = reviewInspection(workspace);
        return git.reviewFile(path, maximumBytes);
    }

    /**
     * Change only the selected index entry. Stage the exact observed bytes, never a newly
     * traversed directory or a path supplied to a shell. Unstage restores the HEAD entry
     * (or removes an entry absent from HEAD) and does not check out any working-tree file.
     * Local Git's own index lock protects publication; external editors are not covered by
     * the application's execution gate. An uncertain result is never automatically replayed.
     */
    public static ReviewFile editReviewedIndex(Path workspace, String path, ReviewFile expected,
            ReviewRevision working, String operation, int maximumBytes, Runnable verifyWorking) {
        requireRelativePath(path);
        if (!Set.of("stage", "unstage").contains(operation) || expected == null || working == null
                || maximumBytes < 1 || maximumBytes > 256 * 1024)
            throw conflict("A reviewed index operation is required");
        Inspection git = reviewInspection(workspace);
        ReviewIdentity identity = git.reviewIdentity();
        git.requireIndexWritePolicy(path);
        ReviewFile before = git.reviewFile(path, maximumBytes);
        if (!before.equals(expected)) throw conflict("The selected Git revision changed; refresh before editing the index");
        String inventory = git.text("ls-files", "--stage", "-z");
        ReviewRevision target;
        if (operation.equals("stage")) {
            if (before.staged().equals(working)) throw conflict("The selected file has no reviewed unstaged text or mode change");
            target = working;
            if (!before.staged().present() && working.present()) {
                CommandResult ignored = git.command("check-ignore", "--quiet", "--", path);
                if (ignored.exit() != 1) throw conflict("Ignored or unverifiable untracked files cannot be staged here");
            }
            if (working.present()) {
                CommandResult mode = git.command("config", "--bool", "--get", "core.filemode");
                if (mode.exit() != 1 && (mode.exit() != 0 || !Set.of("true","false").contains(mode.output().strip())))
                    throw conflict("Cannot verify Git executable-bit policy");
                if (mode.exit() == 0 && mode.output().strip().equals("false"))
                    target = new ReviewRevision(true, before.staged().present() ? before.staged().mode() : "100644", working.content());
            }
        } else {
            if (before.committed().equals(before.staged())) throw conflict("The selected file has no staged change");
            target = before.committed();
        }
        verifyWorking.run();
        Path emptyHooks = null;
        try {
            // Refuse active hooks first, and protect the exact write commands against a
            // hook appearing after that inspection. No repository-provided command runs.
            emptyHooks = Files.createTempDirectory("execvori-index-hooks-");
            String object = null;
            if (target.present()) {
                byte[] content = target.content().getBytes(StandardCharsets.UTF_8);
                if (!Set.of("100644", "100755").contains(target.mode()) || content.length > maximumBytes
                        || target.content().indexOf('\0') >= 0)
                    throw conflict("Only reviewed bounded ordinary text files can be staged");
                String raw = git.inputText(content, emptyHooks, "hash-object", "--stdin", "--no-filters").strip();
                if (!raw.matches("[a-f0-9]{40}|[a-f0-9]{64}")) throw conflict("Git returned an invalid blob identity");
                if (operation.equals("stage")) {
                    // Refuse ambiguous conversion policies without ever running a
                    // filter-aware Git hash command.
                    git.requireRawTextPolicy(path, target.content());
                    object = git.inputText(content, emptyHooks, "hash-object", "-w", "--stdin", "--no-filters").strip();
                    if (!raw.equals(object)) throw conflict("The written blob identity did not match the reviewed content");
                } else {
                    // The committed object already exists. Verify its identity without writing a blob.
                    object = raw;
                    if (!git.text("cat-file", "-t", object).strip().equals("blob"))
                        throw conflict("The committed blob is unavailable");
                }
            }
            if (!identity.equals(git.reviewIdentity()) || !before.equals(git.reviewFile(path, maximumBytes))
                    || !inventory.equals(git.text("ls-files", "--stage", "-z")))
                throw conflict("HEAD or the index changed while preparing the operation; refresh");
            git.requireIndexWritePolicy(path);
            verifyWorking.run();
            if (target.present())
                git.inputText(null, emptyHooks, "update-index", "--add", "--cacheinfo", target.mode(), object, path);
            else
                git.inputText(null, emptyHooks, "update-index", "--force-remove", "--", path);
            ReviewFile after = git.reviewFile(path, maximumBytes);
            if (!identity.equals(git.reviewIdentity()) || !after.committed().equals(before.committed())
                    || !after.staged().equals(target)
                    || !otherIndexEntries(inventory, path).equals(otherIndexEntries(git.text("ls-files", "--stage", "-z"), path)))
                throw conflict("Index operation could not be verified; inspect Git status before retrying");
            verifyWorking.run();
            return after;
        } catch (IOException unavailable) {
            throw conflict("Index operation refused or not confirmed; inspect Git status before retrying");
        } finally {
            if (emptyHooks != null) try { Files.deleteIfExists(emptyHooks); } catch (IOException ignored) { }
        }
    }

    private static List<String> otherIndexEntries(String inventory, String path) {
        return zeroSeparated(inventory).stream().filter(entry -> {
            int tab = entry.indexOf('\t');
            if (tab < 0) throw conflict("Git returned an invalid index inventory");
            return !entry.substring(tab + 1).equals(path);
        }).toList();
    }

    private static Inspection reviewInspection(Path workspace) {
        // This slice deliberately supports a direct local checkout, not arbitrary .git pointers.
        Inspection git = new Inspection(workspace, "0".repeat(40), System.nanoTime() + TimeUnit.SECONDS.toNanos(30), true);
        git.reviewIdentity();
        git.requireSafeReadConfiguration();
        return git;
    }

    private record ReviewIdentity(String head, String rootIdentity, String metadataIdentity) { }

    /** Conservative path ownership overlaps, including file/directory replacement, never a Git merge verdict. */
    public static List<Overlap> overlaps(Map<String, Snapshot> snapshots) {
        List<Map.Entry<String, Snapshot>> nodes = List.copyOf(snapshots.entrySet());
        if (nodes.isEmpty()) return List.of();
        Snapshot identity = nodes.getFirst().getValue();
        boolean ignoreCase = nodes.stream().anyMatch(node -> node.getValue().caseInsensitive());
        var paths = new TreeMap<String, List<PathOwner>>();
        int count = 0;
        for (var node : nodes) {
            if (!identity.commonDirectory().equals(node.getValue().commonDirectory())
                    || !identity.baseCommit().equals(node.getValue().baseCommit())) {
                throw conflict("Workflow evidence requires one shared repository and exact common base");
            }
            for (ChangedPath path : node.getValue().changes()) {
                if (++count > 32_768) throw conflict("Workflow evidence exceeds its 32,768 graph-wide changed-path limit");
                String key = Normalizer.normalize(path.path(), Normalizer.Form.NFC);
                if (ignoreCase) key = key.toLowerCase(Locale.ROOT);
                paths.computeIfAbsent(key, ignored -> new ArrayList<>()).add(new PathOwner(node.getKey(), path.path()));
            }
        }
        List<Overlap> result = new ArrayList<>();
        // Exact-name collisions and ancestor lookups are proportional to the bounded path
        // inventory/depth plus actual overlaps. Unrelated files never require pairwise scans.
        for (var entry : paths.entrySet()) {
            List<PathOwner> owners = entry.getValue();
            for (int left = 0; left < owners.size(); left++) {
                for (int right = left + 1; right < owners.size(); right++) addOverlap(result, owners.get(left), owners.get(right));
            }
            for (int slash = entry.getKey().indexOf('/'); slash >= 0; slash = entry.getKey().indexOf('/', slash + 1)) {
                List<PathOwner> ancestors = paths.get(entry.getKey().substring(0, slash));
                if (ancestors != null) {
                    for (PathOwner ancestor : ancestors) for (PathOwner owner : owners) addOverlap(result, ancestor, owner);
                }
            }
        }
        return List.copyOf(result);
    }

    private static void addOverlap(List<Overlap> result, PathOwner a, PathOwner b) {
        if (a.node().equals(b.node())) return;
        if (result.size() >= MAX_PATHS) throw conflict("Workflow evidence exceeds its 4096 path-overlap limit");
        result.add(new Overlap(a.node(), a.path(), b.node(), b.path()));
    }

    private record PathOwner(String node, String path) { }

    public static String digest(String text) {
        return HexFormat.of().formatHex(sha256().digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    private static String fingerprint(Identity repository, String base, List<ChangedPath> paths,
            List<String> ignored, String index) {
        MessageDigest hash = sha256();
        for (String value : List.of(repository.toString(), base, index)) update(hash, value);
        for (ChangedPath path : paths) {
            update(hash, path.path()); update(hash, path.kind()); update(hash, Long.toString(path.bytes()));
            update(hash, path.sha256()); update(hash, path.mode());
        }
        ignored.forEach(path -> update(hash, path));
        return HexFormat.of().formatHex(hash.digest());
    }

    private static ChangedPath snapshotPath(Path root, String relative, long bytesRemaining) {
        Path path = resolveOrdinaryParents(root, relative);
        try {
            if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
                return new ChangedPath(relative, "DELETED", 0, "-", "absent");
            }
            BasicFileAttributes before = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (before.isSymbolicLink()) {
                String target = Files.readSymbolicLink(path).toString();
                BasicFileAttributes after = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!sameFile(before, after) || !target.equals(Files.readSymbolicLink(path).toString())) throw changed();
                resolveOrdinaryParents(root, relative);
                return new ChangedPath(relative, "SYMLINK", target.getBytes(StandardCharsets.UTF_8).length, digest(target), "120000");
            }
            if (before.isDirectory()) {
                // A tracked file can have been replaced by an untracked directory. Its children
                // appear independently in the untracked inventory; the former file is deleted.
                return new ChangedPath(relative, "DIRECTORY_REPLACEMENT", 0, "-", "directory");
            }
            if (!before.isRegularFile()) throw conflict("Workflow evidence refuses special files in changed paths");
            if (before.size() > MAX_FILE_BYTES || before.size() > bytesRemaining) {
                throw conflict("Workflow evidence exceeds its 32 MiB file or 128 MiB aggregate hashing budget");
            }
            MessageDigest hash = sha256();
            String mode = fileMode(path);
            long total = 0;
            Set<OpenOption> options = Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
            try (SeekableByteChannel channel = Files.newByteChannel(path, options)) {
                ByteBuffer buffer = ByteBuffer.allocate(64 * 1024);
                while (channel.read(buffer) != -1) {
                    buffer.flip(); total += buffer.remaining();
                    if (total > MAX_FILE_BYTES || total > bytesRemaining) throw changed();
                    hash.update(buffer); buffer.clear();
                }
            }
            BasicFileAttributes after = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!sameFile(before, after) || total != before.size() || !mode.equals(fileMode(path))) throw changed();
            resolveOrdinaryParents(root, relative);
            return new ChangedPath(relative, "FILE", total, HexFormat.of().formatHex(hash.digest()), mode);
        } catch (IOException | UnsupportedOperationException problem) {
            throw conflict("Cannot safely inspect a changed path without following links; no evidence was saved");
        }
    }

    private static Path resolveOrdinaryParents(Path root, String relative) {
        requireRelativePath(relative);
        Path result = root;
        String[] components = relative.split("/", -1);
        try {
            if (!root.toRealPath().equals(root)) throw changed();
            for (int index = 0; index < components.length - 1; index++) {
                result = result.resolve(components[index]);
                if (Files.notExists(result, LinkOption.NOFOLLOW_LINKS)) {
                    // Deleted directories have no bytes to read. Remaining path components still
                    // pass lexical validation and cannot escape the authorized checkout.
                    for (int rest = index + 1; rest < components.length; rest++) result = result.resolve(components[rest]);
                    return result;
                }
                if (!Files.isDirectory(result, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(result)) {
                    throw conflict("Workflow evidence refuses changed paths through a symlink or non-directory parent");
                }
            }
            return result.resolve(components[components.length - 1]);
        } catch (IOException error) {
            throw conflict("The authorized checkout identity cannot be verified");
        }
    }

    private static void requireRelativePath(String path) {
        if (path == null || path.isBlank() || path.length() > 4096 || path.startsWith("/") || path.contains("\\")
                || path.chars().anyMatch(Character::isISOControl) || Path.of(path).isAbsolute()
                || path.chars().filter(value -> value == '/').count() > 127
                || Arrays.stream(path.split("/", -1)).anyMatch(part -> part.isEmpty() || part.equals(".")
                    || part.equals("..") || part.equalsIgnoreCase(".git"))) {
            throw conflict("Workflow evidence refuses ambiguous or unsupported repository paths");
        }
    }

    private static boolean sameFile(BasicFileAttributes a, BasicFileAttributes b) {
        return Objects.equals(a.fileKey(), b.fileKey()) && a.size() == b.size()
                && a.lastModifiedTime().equals(b.lastModifiedTime()) && a.creationTime().equals(b.creationTime())
                && a.isRegularFile() == b.isRegularFile() && a.isSymbolicLink() == b.isSymbolicLink();
    }

    private static String fileMode(Path path) throws IOException {
        try {
            Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS);
            return permissions.contains(PosixFilePermission.OWNER_EXECUTE) ? "100755" : "100644";
        } catch (UnsupportedOperationException unsupported) {
            return "platform-file-mode-unavailable";
        }
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("SHA-256 unavailable", impossible); }
    }

    private static void update(MessageDigest hash, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        hash.update(ByteBuffer.allocate(4).putInt(bytes.length).array()); hash.update(bytes);
    }

    private record Identity(String commonDirectory, String gitDirectory, String head, String branch, String identity, boolean caseInsensitive) { }
    private record CommandResult(int exit, String output) { }

    private static final class Inspection {
        private final Path workspace;
        private final String baseCommit;
        private final long deadline;
        private final boolean fileReview;

        Inspection(Path workspace, String baseCommit, long deadline) {
            this(workspace, baseCommit, deadline, false);
        }

        Inspection(Path workspace, String baseCommit, long deadline, boolean fileReview) {
            this.workspace = Objects.requireNonNull(workspace, "workspace").normalize();
            this.baseCommit = baseCommit;
            this.deadline = deadline;
            this.fileReview = fileReview;
            if (!this.workspace.isAbsolute() || baseCommit == null || !baseCommit.matches("[a-f0-9]{40}|[a-f0-9]{64}")) {
                throw conflict("Workflow evidence requires a canonical absolute checkout and exact base commit");
            }
            try {
                if (!this.workspace.toRealPath().equals(this.workspace)
                        || Files.isSymbolicLink(this.workspace.resolve(".git"))
                        || !Files.exists(this.workspace.resolve(".git"), LinkOption.NOFOLLOW_LINKS)) {
                    throw conflict("Workflow evidence requires the unchanged canonical checkout root");
                }
            } catch (IOException missing) {
                throw conflict("The authorized workflow checkout is not accessible");
            }
        }

        private ReviewIdentity reviewIdentity() {
            requireTime();
            try {
                Path metadata = workspace.resolve(".git");
                if (!workspace.toRealPath().equals(workspace) || !Files.isDirectory(metadata, LinkOption.NOFOLLOW_LINKS)
                        || !metadata.toRealPath().equals(metadata)
                        || Files.exists(metadata.resolve("commondir"), LinkOption.NOFOLLOW_LINKS))
                    throw conflict("Git file review currently requires a direct local repository root, not a linked worktree");
                Path objects = metadata.resolve("objects");
                if (!Files.isDirectory(objects, LinkOption.NOFOLLOW_LINKS) || !objects.toRealPath().equals(objects))
                    throw conflict("Git object directory is not an ordinary local directory");
                for (String name : List.of("info", "pack")) {
                    Path child = objects.resolve(name);
                    if (Files.exists(child, LinkOption.NOFOLLOW_LINKS)
                            && (!Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS) || !child.toRealPath().equals(child)))
                        throw conflict("Git object metadata uses an unsupported link");
                }
                for (String name : List.of("alternates", "http-alternates")) {
                    if (Files.exists(objects.resolve("info").resolve(name), LinkOption.NOFOLLOW_LINKS))
                        throw conflict("Git review does not read alternate object stores");
                }
                for (String name : List.of("HEAD", "index", "config", "config.worktree")) {
                    Path entry = metadata.resolve(name);
                    if (Files.exists(entry, LinkOption.NOFOLLOW_LINKS)
                            && (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)
                                || Files.isSymbolicLink(entry)))
                        throw conflict("Git metadata uses an unsupported link");
                }
                String rootKey = fileIdentity(workspace), metadataKey = fileIdentity(metadata);
                if (!workspace.equals(Path.of(text("rev-parse", "--show-toplevel").stripTrailing()).toRealPath())
                        || !metadata.equals(Path.of(text("rev-parse", "--absolute-git-dir").stripTrailing()).toRealPath())
                        || !metadata.equals(Path.of(text("rev-parse", "--path-format=absolute", "--git-common-dir").stripTrailing()).toRealPath()))
                    throw conflict("Git directory does not match the selected direct repository");
                CommandResult current = command("rev-parse", "--verify", "--quiet", "HEAD^{commit}");
                String head = current.output().strip();
                if (current.exit() == 1) {
                    // An unborn branch has no committed content yet.
                    CommandResult branch = command("symbolic-ref", "--quiet", "HEAD");
                    if (branch.exit() != 0 || !branch.output().strip().startsWith("refs/heads/"))
                        throw conflict("Cannot establish Git HEAD");
                    head = "";
                } else if (current.exit() != 0 || !head.matches("[a-f0-9]{40}|[a-f0-9]{64}")) {
                    throw conflict("Cannot establish Git HEAD");
                }
                if (!workspace.toRealPath().equals(workspace) || !metadata.toRealPath().equals(metadata)
                        || !rootKey.equals(fileIdentity(workspace)) || !metadataKey.equals(fileIdentity(metadata)))
                    throw conflict("Repository directories changed during inspection");
                return new ReviewIdentity(head, rootKey, metadataKey);
            } catch (IOException | java.nio.file.InvalidPathException failure) {
                throw conflict("Cannot safely inspect the selected local Git repository");
            }
        }

        private ReviewFile reviewFile(String path, int maximumBytes) {
            ReviewIdentity before = reviewIdentity();
            String index = text("ls-files", "--stage", "-z", "--", path);
            String tree = before.head().isEmpty() ? "" : text("ls-tree", "-z", "--full-tree", before.head(), "--", path);
            ReviewRevision committed = reviewBlob(path, tree, false, maximumBytes);
            ReviewRevision staged = reviewBlob(path, index, true, maximumBytes);
            if (!before.equals(reviewIdentity()) || !index.equals(text("ls-files", "--stage", "-z", "--", path)))
                throw conflict("HEAD or the selected index entry changed during review; refresh");
            return new ReviewFile(before.head(), committed, staged);
        }

        private void requireIndexWritePolicy(String path) {
            requireSafeReadConfiguration();
            Path metadata = workspace.resolve(".git");
            for (String operation : INTERRUPTED) {
                if (Files.exists(metadata.resolve(operation), LinkOption.NOFOLLOW_LINKS))
                    throw conflict("Finish or abort the current Git operation before changing the index");
            }
            // A separate operator Git policy must not be silently bypassed.
            if (command("config", "--get", "core.hooksPath").exit() != 1)
                throw conflict("A configured Git hooks path requires your own Git client");
            Path hooks = metadata.resolve("hooks");
            if (Files.exists(hooks, LinkOption.NOFOLLOW_LINKS)) {
                try {
                    if (!Files.isDirectory(hooks, LinkOption.NOFOLLOW_LINKS) || !hooks.toRealPath().equals(hooks))
                        throw conflict("Git hook directory identity is unsupported");
                    try (var entries = Files.list(hooks)) {
                        if (entries.anyMatch(entry -> !entry.getFileName().toString().endsWith(".sample")
                                && !Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)))
                            throw conflict("Active Git hooks require your own Git client");
                    }
                } catch (IOException failure) { throw conflict("Cannot establish the Git hook policy"); }
            }
            for (String option : List.of("core.sparseCheckout", "index.sparse", "core.splitIndex")) {
                CommandResult value = command("config", "--bool", "--get", option);
                if (value.exit() != 1 && (value.exit() != 0 || !value.output().strip().equals("false")))
                    throw conflict("Sparse or split-index configuration requires your own Git client");
            }
            for (String entry : zeroSeparated(text("ls-files", "-v", "-z", "--", path))) {
                if (entry.length() < 3 || entry.charAt(0) != 'H' || !entry.substring(2).equals(path))
                    throw conflict("Clear hidden index flags and select a single ordinary file");
            }
        }

        private void requireRawTextPolicy(String path, String content) {
            List<String> names = List.of("filter", "working-tree-encoding", "ident", "text", "eol", "crlf");
            List<String> fields = zeroSeparated(text("check-attr", "-z", "filter", "working-tree-encoding", "ident", "text", "eol", "crlf", "--", path));
            if (fields.size() != names.size() * 3) throw conflict("Cannot establish the selected file's Git attributes");
            Map<String,String> values = new java.util.LinkedHashMap<>();
            for (int i = 0; i < names.size(); i++) {
                if (!fields.get(i * 3).equals(path) || !fields.get(i * 3 + 1).equals(names.get(i)))
                    throw conflict("Cannot establish the selected file's Git attributes");
                values.put(names.get(i), fields.get(i * 3 + 2));
            }
            for (String key : List.of("filter", "working-tree-encoding", "ident")) {
                if (!Set.of("unspecified", "unset").contains(values.get(key)))
                    throw conflict("Configured Git filters, encoding or ident transformations require your own Git client");
            }
            // LF-only content has no CRLF bytes for a clean conversion to remove.
            // For any CR bytes, require an explicit non-converting policy rather
            // than guessing at Git's text/auto, existing-index or autocrlf behavior.
            if (content.indexOf('\r') >= 0) {
                CommandResult automatic = command("config", "--get", "core.autocrlf");
                boolean plain = (automatic.exit() == 1 || (automatic.exit() == 0 && automatic.output().strip().equalsIgnoreCase("false")))
                        && values.get("text").equals("unspecified")
                        && Set.of("unspecified", "unset").contains(values.get("eol"))
                        && Set.of("unspecified", "unset").contains(values.get("crlf"));
                boolean explicitlyRaw = values.get("text").equals("unset")
                        && Set.of("unspecified", "unset").contains(values.get("eol"))
                        && Set.of("unspecified", "unset").contains(values.get("crlf"));
                if (!plain && !explicitlyRaw)
                    throw conflict("The reviewed CR/CRLF bytes may require Git conversion; use your Git client");
            }
        }

        private String inputText(byte[] input, Path hooks, String... args) {
            CommandResult result = command(input, hooks, args);
            if (result.exit() != 0) throw conflict("Git refused the selected index operation; refresh before retrying");
            return result.output();
        }

        private ReviewRevision reviewBlob(String path, String entries, boolean index, int maximumBytes) {
            String mode = null, object = null;
            for (String entry : zeroSeparated(entries)) {
                int tab = entry.indexOf('\t');
                if (tab < 0) throw conflict("Git returned an invalid file entry");
                if (!entry.substring(tab + 1).equals(path))
                    throw conflict("Select an individual file, not a directory");
                String[] fields = entry.substring(0, tab).split(" ");
                if (fields.length != 3 || (index ? !fields[2].equals("0") : !fields[1].equals("blob"))
                        || !Set.of("100644", "100755").contains(fields[0]) || mode != null)
                    throw conflict("Git review supports ordinary files without unresolved merge stages");
                mode = fields[0];
                object = index ? fields[1] : fields[2];
            }
            if (object == null) return new ReviewRevision(false, "", "");
            if (!object.matches("[a-f0-9]{40}|[a-f0-9]{64}"))
                throw conflict("Git returned an invalid object identity");
            String size = text("cat-file", "-s", object).strip();
            long length;
            try { length = Long.parseLong(size); }
            catch (NumberFormatException invalid) { throw conflict("Git object size is invalid"); }
            if (length < 0 || length > maximumBytes) throw conflict("Git file exceeds the 256 KiB text review limit");
            String content = text("cat-file", "blob", object);
            if (content.indexOf('\0') >= 0 || content.getBytes(StandardCharsets.UTF_8).length != length)
                throw conflict("Git review supports bounded UTF-8 text, not binary objects");
            return new ReviewRevision(true, mode, content);
        }

        private Identity identity() {
            requireTime();
            try {
                if (!workspace.toRealPath().equals(workspace) || Files.isSymbolicLink(workspace.resolve(".git"))
                        || !Files.exists(workspace.resolve(".git"), LinkOption.NOFOLLOW_LINKS)) {
                    throw conflict("The workflow checkout root or Git pointer changed identity");
                }
                Path top = Path.of(text("rev-parse", "--show-toplevel").stripTrailing()).toRealPath();
                Path common = Path.of(text("rev-parse", "--path-format=absolute", "--git-common-dir").stripTrailing()).toRealPath();
                Path git = Path.of(text("rev-parse", "--absolute-git-dir").stripTrailing()).toRealPath();
                if (!workspace.equals(top)) throw conflict("Workflow evidence requires the exact authorized repository root");
                for (String operation : INTERRUPTED) {
                    if (Files.exists(git.resolve(operation), LinkOption.NOFOLLOW_LINKS)) {
                        throw conflict("Finish or abort the existing Git merge, rebase, cherry-pick or bisect before workflow operations");
                    }
                }
                String head = text("rev-parse", "--verify", "HEAD^{commit}").strip();
                String base = text("rev-parse", "--verify", "--end-of-options", baseCommit + "^{commit}").strip();
                String branch = text("symbolic-ref", "--quiet", "HEAD").strip();
                if (!base.equals(baseCommit) || !head.matches("[a-f0-9]{40}|[a-f0-9]{64}") || !branch.startsWith("refs/heads/")) {
                    throw conflict("The workflow base or checked-out branch is not recognized");
                }
                CommandResult ignoreCase = command("config", "--bool", "--get", "core.ignorecase");
                if (ignoreCase.exit() != 1 && (ignoreCase.exit() != 0
                        || !Set.of("true", "false").contains(ignoreCase.output().strip()))) {
                    throw conflict("Cannot establish the repository's filename case policy");
                }
                String identity = fileIdentity(workspace) + ":" + fileIdentity(common) + ":" + fileIdentity(git);
                return new Identity(common.toString(), git.toString(), head, branch, identity, ignoreCase.output().strip().equals("true"));
            } catch (IOException | java.nio.file.InvalidPathException problem) {
                throw conflict("Cannot verify the workflow checkout's Git identity");
            }
        }

        private String requireOrdinaryIndex() {
            String flags = text("ls-files", "-v", "-z");
            for (String entry : zeroSeparated(flags)) {
                if (entry.length() < 3 || Character.isLowerCase(entry.charAt(0)) || entry.charAt(0) == 'S') {
                    throw conflict("Clear assume-unchanged and skip-worktree flags before workflow operations");
                }
            }
            String index = text("ls-files", "--stage", "-z");
            for (String entry : zeroSeparated(index)) {
                int tab = entry.indexOf('\t');
                if (tab < 0) throw conflict("Git returned an unexpected index entry");
                String[] fields = entry.substring(0, tab).split(" ");
                if (fields.length != 3 || !fields[2].equals("0") || fields[0].equals("160000")) {
                    throw conflict("Workflow evidence does not support unresolved index entries or submodule checkouts");
                }
                requireRelativePath(entry.substring(tab + 1));
            }
            String baseTree = text("ls-tree", "-r", "-z", "--full-tree", baseCommit);
            for (String entry : zeroSeparated(baseTree)) {
                if (entry.startsWith("160000 ")) throw conflict("Workflow evidence does not support submodules in its base tree");
            }
            return index;
        }

        private void requireSafeReadConfiguration() {
            CommandResult filters = command("config", "--get-regexp", "^filter\\..*\\.(clean|smudge|process)$");
            if (filters.exit() != 1) {
                throw conflict("Workflow evidence cannot read a checkout while Git clean, smudge or process filters are configured");
            }
            CommandResult partial = command("config", "--get-regexp", "^(extensions\\.partialclone|remote\\..*\\.promisor)$");
            if (partial.exit() != 1) throw conflict("Workflow evidence requires a complete local repository and will not fetch missing objects");
        }

        private List<String> paths(String... args) {
            List<String> result = zeroSeparated(text(args));
            result.forEach(WorkflowGitEvidence::requireRelativePath);
            return result.stream().sorted().distinct().toList();
        }

        private String text(String... args) {
            CommandResult result = command(args);
            if (result.exit() != 0) throw conflict("Git refused a read-only workflow evidence operation; inspect the local repository");
            return result.output();
        }

        private void requireTime() {
            if (System.nanoTime() > deadline) throw conflict("Workflow evidence exceeded its inspection deadline; no partial result was saved");
        }

        private CommandResult command(String... args) {
            return command(null, null, args);
        }

        private CommandResult command(byte[] inputBytes, Path emptyHooks, String... args) {
            requireTime();
            Process process = null;
            OwnedGitProcess owned = null;
            Thread reader = null, writer = null;
            try {
                List<String> argv = new ArrayList<>(List.of("git", "--no-optional-locks", "-c", "core.fsmonitor=false",
                        "-c", "submodule.recurse=false", "-C", workspace.toString()));
                if (fileReview) {
                    argv.add(1, "--literal-pathspecs");
                    argv.add(1, "--no-replace-objects");
                }
                if (emptyHooks != null) argv.addAll(1, List.of("-c", "core.hooksPath=" + emptyHooks));
                argv.addAll(List.of(args));
                ProcessBuilder builder = new ProcessBuilder(argv).directory(workspace.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
                for (String key : List.of("GIT_DIR", "GIT_WORK_TREE", "GIT_COMMON_DIR", "GIT_INDEX_FILE", "GIT_OBJECT_DIRECTORY",
                        "GIT_ALTERNATE_OBJECT_DIRECTORIES", "GIT_NAMESPACE", "GIT_EXTERNAL_DIFF", "GIT_DIFF_OPTS")) {
                    builder.environment().remove(key);
                }
                builder.environment().put("GIT_OPTIONAL_LOCKS", "0");
                builder.environment().put("GIT_TERMINAL_PROMPT", "0");
                builder.environment().put("GIT_NO_LAZY_FETCH", "1");
                if (fileReview) {
                    builder.environment().put("GIT_NO_REPLACE_OBJECTS", "1");
                    builder.environment().put("GIT_PAGER", "cat");
                    builder.environment().remove("GIT_CONFIG");
                    builder.environment().remove("GIT_CONFIG_PARAMETERS");
                    builder.environment().remove("GIT_CONFIG_COUNT");
                }
                process = builder.start(); owned = new OwnedGitProcess(process);
                var writeFailure = new java.util.concurrent.atomic.AtomicBoolean();
                if (inputBytes == null) process.getOutputStream().close();
                else {
                    var output = process.getOutputStream();
                    writer = Thread.ofPlatform().daemon().name("git-index-input").start(() -> {
                        try (output) { output.write(inputBytes); output.flush(); }
                        catch (IOException failure) { writeFailure.set(true); }
                    });
                }
                var input = process.getInputStream();
                AtomicReference<byte[]> bytes = new AtomicReference<>();
                reader = Thread.ofPlatform().daemon().name("git-evidence-output").start(() -> {
                    try (input) { bytes.set(input.readNBytes(MAX_GIT_BYTES + 1)); }
                    catch (IOException ignored) { }
                });
                long remaining = Math.max(1, Math.min(TimeUnit.SECONDS.toMillis(10), TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())));
                if (!owned.waitFor(remaining, TimeUnit.MILLISECONDS)) throw conflict("Git workflow evidence inspection timed out");
                reader.join(1000);
                if (writer != null) {
                    writer.join(1000);
                    if (writer.isAlive() || writeFailure.get()) throw conflict("Git did not accept the complete reviewed input");
                }
                if (reader.isAlive() || bytes.get() == null || bytes.get().length > MAX_GIT_BYTES) {
                    throw conflict("Git workflow evidence exceeded its output limit");
                }
                String output = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.get())).toString();
                return new CommandResult(process.exitValue(), output);
            } catch (CharacterCodingException unsupported) {
                throw conflict("Workflow evidence requires UTF-8 repository paths");
            } catch (IOException failed) {
                throw conflict("An accessible Git executable and local repository are required for workflow evidence");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw conflict("Workflow evidence inspection was interrupted; no partial result was saved");
            } finally {
                boolean cleanupUnconfirmed = !OwnedGitProcess.stop(owned, process);
                if (reader != null && reader.isAlive()) reader.interrupt();
                if (writer != null && writer.isAlive()) writer.interrupt();
                if (cleanupUnconfirmed) throw conflict("Git evidence process cleanup was not confirmed; inspect its owned processes");
            }
        }
    }

    private static List<String> zeroSeparated(String value) {
        if (value.isEmpty()) return List.of();
        if (!value.endsWith("\0")) throw conflict("Git returned an incomplete path inventory");
        return Arrays.asList(value.substring(0, value.length() - 1).split("\0", -1));
    }

    private static String fileIdentity(Path path) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isDirectory()) throw conflict("The workflow repository identity is not a directory");
        return Objects.toString(attributes.fileKey(), "unavailable") + ":" + attributes.creationTime();
    }

    private static WorktreeConflictException changed() {
        return conflict("A changed file was replaced or modified during evidence capture; no partial result was saved");
    }

    private static WorktreeConflictException conflict(String message) { return new WorktreeConflictException(message); }
}
