package io.execvori.server.worker;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Same-user cross-process ownership. Locks live outside all model-accessible workspaces. */
final class HostWorkspaceOwnership implements AutoCloseable {
    private static final Map<Path, List<Path>> JVM_OWNERS = new LinkedHashMap<>();
    private final Path slot;
    private final FileChannel channel;
    private final FileLock lock;
    private final List<Path> roots;
    private UUID activeLease;

    private HostWorkspaceOwnership(Path slot, FileChannel channel, FileLock lock, List<Path> roots, UUID activeLease) {
        this.slot = slot; this.channel = channel; this.lock = lock; this.roots = List.copyOf(roots); this.activeLease = activeLease;
    }

    static synchronized HostWorkspaceOwnership acquire(Path state, List<Path> roots) throws Exception {
        Path base = Path.of(System.getProperty("user.home"), ".execvori", "worker-ownership").toAbsolutePath().normalize();
        for (Path root : roots) if (root.startsWith(base) || base.startsWith(root)) {
            throw new IOException("Worker workspaces must exclude the host ownership registry");
        }
        base = PrivateWorkerFiles.directory(base);
        String claimName = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(state.toString().getBytes(StandardCharsets.UTF_8)));
        Path ownSlot = base.resolve(claimName + ".claim");
        Path registry = base.resolve("registry.lock");
        if (Files.exists(registry, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(registry, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Host ownership registry is not a regular file");
        }
        try (FileChannel registryChannel = FileChannel.open(registry, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            PrivateWorkerFiles.restrict(registry, false);
            // A bounded acquisition avoids a wedged registry silently permitting another writer.
            FileLock registryLock = null;
            long until = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
            while (registryLock == null && System.nanoTime() < until) {
                try { registryLock = registryChannel.tryLock(); }
                catch (OverlappingFileLockException occupied) { /* Another in-process registration is finishing. */ }
                if (registryLock == null) Thread.sleep(20);
            }
            if (registryLock == null) throw new IOException("Host workspace registry is busy");
            try {
                try (var files = Files.list(base)) {
                    for (Path other : files.filter(path -> path.getFileName().toString().endsWith(".claim")).toList()) {
                        List<Path> inProcess = JVM_OWNERS.get(other);
                        if (inProcess != null) {
                            requireDistinct(roots, inProcess);
                            continue;
                        }
                        if (!Files.isRegularFile(other, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid host workspace claim");
                        try (FileChannel probe = FileChannel.open(other, StandardOpenOption.READ, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                            FileLock unused = probe.tryLock();
                            Path metadata = other.resolveSibling(other.getFileName() + ".json");
                            boolean unusedSlot = unused != null;
                            if (unused != null) unused.release();
                            if (unusedSlot && !Files.exists(metadata, LinkOption.NOFOLLOW_LINKS)) continue;
                            JsonNode record = RemoteWorkerConfig.JSON.readTree(PrivateWorkerFiles.readBounded(metadata, 65_536));
                            boolean retained = record.hasNonNull("activeLeaseId");
                            if (unusedSlot && (!retained || other.equals(ownSlot))) continue;
                            JsonNode rootList = record.get("roots");
                            if (rootList == null || !rootList.isArray() || rootList.isEmpty() || rootList.size() > 64) throw new IOException("Invalid active workspace claim");
                            java.util.ArrayList<Path> paths = new java.util.ArrayList<>();
                            for (JsonNode entry : rootList) {
                                if (!entry.isTextual()) throw new IOException("Invalid active workspace identity");
                                Path path = Path.of(entry.textValue());
                                if (!path.isAbsolute() || !path.equals(path.normalize())) throw new IOException("Invalid active workspace path");
                                paths.add(path);
                            }
                            requireDistinct(roots, paths);
                        }
                    }
                }
                Path slot = ownSlot;
                if (JVM_OWNERS.containsKey(slot)) throw new IOException("This Worker state already owns host workspaces");
                FileChannel claim = FileChannel.open(slot, StandardOpenOption.CREATE, StandardOpenOption.READ,
                        StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                FileLock claimed = null;
                try {
                    PrivateWorkerFiles.restrict(slot, false);
                    claimed = claim.tryLock();
                    if (claimed == null) throw new IOException("Another Worker owns this host claim");
                    // Windows locks are mandatory: keep readable metadata in a separate private file.
                    // The short registry lock serializes its atomic replacement with all inspectors.
                    Path metadata = slot.resolveSibling(slot.getFileName() + ".json");
                    UUID retained = null;
                    if (Files.exists(metadata, LinkOption.NOFOLLOW_LINKS)) {
                        JsonNode prior = RemoteWorkerConfig.JSON.readTree(PrivateWorkerFiles.readBounded(metadata, 65_536));
                        if (prior.hasNonNull("activeLeaseId")) retained = UUID.fromString(prior.get("activeLeaseId").textValue());
                    }
                    HostWorkspaceOwnership result = new HostWorkspaceOwnership(slot, claim, claimed, roots, retained);
                    result.persist();
                    JVM_OWNERS.put(slot, List.copyOf(roots));
                    return result;
                } catch (Exception failure) {
                    if (claimed != null) claimed.release();
                    claim.close();
                    throw failure;
                }
            } finally { registryLock.release(); }
        }
    }

    synchronized void begin(UUID leaseId) throws IOException {
        if (activeLease != null) throw new IOException("An earlier Worker lease still requires stopped-process reconciliation");
        activeLease = leaseId;
        persist();
    }

    synchronized UUID pendingLease() { return activeLease; }

    synchronized void stopped(UUID leaseId) throws IOException {
        if (activeLease == null) return;
        if (!activeLease.equals(leaseId)) throw new IOException("The stopped lease does not own the host workspace claim");
        activeLease = null;
        persist();
    }

    private void persist() throws IOException {
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("roots", roots.stream().map(Path::toString).toList());
        record.put("activeLeaseId", activeLease);
        PrivateWorkerFiles.write(slot.resolveSibling(slot.getFileName() + ".json"), RemoteWorkerConfig.JSON.writeValueAsBytes(record));
    }

    private static void requireDistinct(List<Path> requested, List<Path> owned) throws IOException {
        for (Path left : requested) for (Path right : owned) if (left.startsWith(right) || right.startsWith(left)) {
            throw new IOException("Another local Worker owns an overlapping workspace");
        }
    }

    @Override public void close() throws IOException {
        synchronized (HostWorkspaceOwnership.class) {
            try { if (lock.isValid()) lock.release(); }
            finally {
                channel.close();
                JVM_OWNERS.remove(slot);
            }
        }
        // Retain the inode. Future owners test its OS lock; stale metadata grants no authority.
    }
}
