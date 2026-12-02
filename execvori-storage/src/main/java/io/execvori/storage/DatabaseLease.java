package io.execvori.storage;

import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreException;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.LinkOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** OS ownership of one canonical database path, retained for the entire store lifetime. */
final class DatabaseLease implements AutoCloseable {
    // On POSIX, closing any descriptor for an inode can release this process's existing locks.
    // Reserve before opening a second descriptor, not merely before tryLock().
    private static final Set<Path> JVM_OWNERS = ConcurrentHashMap.newKeySet();
    private final Path database;
    private final FileChannel channel;
    private final FileLock lock;
    private final DatabaseFileIdentity.Identity identity;
    private boolean closed;

    private DatabaseLease(Path database, FileChannel channel, FileLock lock, DatabaseFileIdentity.Identity identity) {
        this.database = database;
        this.channel = channel;
        this.lock = lock;
        this.identity = identity;
    }

    static DatabaseLease acquire(Path path) {
        return acquire(path, Mode.CREATE_IF_ABSENT);
    }

    static DatabaseLease acquireExisting(Path path) {
        return acquire(path, Mode.EXISTING);
    }

    /** Reserve a missing destination without creating a valid or partially initialized database. */
    static DatabaseLease reserveNew(Path path) {
        return acquire(path, Mode.NEW_DESTINATION);
    }

    private enum Mode { CREATE_IF_ABSENT, EXISTING, NEW_DESTINATION }

    private static DatabaseLease acquire(Path path, Mode mode) {
        Objects.requireNonNull(path, "dbPath");
        FileChannel channel = null;
        FileLock lock = null;
        Path reservedPath = null;
        try {
            Path requested = path.toAbsolutePath().normalize();
            if (mode == Mode.EXISTING && !Files.isRegularFile(requested)) {
                throw new StoreException("The database must be an existing regular file");
            }
            if (mode != Mode.EXISTING) Files.createDirectories(requested.getParent());
            if (mode == Mode.NEW_DESTINATION && Files.exists(requested, LinkOption.NOFOLLOW_LINKS)) {
                throw new StoreConflictException("The snapshot destination already exists; choose a new file");
            }
            Path canonical = Files.exists(requested) ? requested.toRealPath()
                    : requested.getParent().toRealPath().resolve(requested.getFileName());
            if (Files.isDirectory(canonical)) {
                throw new StoreException("The database path must be a file");
            }
            DatabaseFileIdentity.Identity before = Files.exists(canonical, LinkOption.NOFOLLOW_LINKS)
                    ? DatabaseFileIdentity.requireSingleLink(canonical) : null;
            if (!JVM_OWNERS.add(canonical)) {
                throw new StoreConflictException("The database is already owned by another execution store");
            }
            reservedPath = canonical;
            Path lockPath = canonical.resolveSibling(canonical.getFileName() + ".lock");
            channel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            restrictPermissions(lockPath);
            try {
                lock = channel.tryLock();
            } catch (OverlappingFileLockException e) {
                throw new StoreConflictException("The database is already owned by another execution store", e);
            }
            if (lock == null) {
                throw new StoreConflictException("The database is already owned by another process");
            }
            if (mode == Mode.EXISTING && !Files.isRegularFile(canonical, LinkOption.NOFOLLOW_LINKS)) {
                throw new StoreException("The database must be an existing regular file");
            }
            if (mode == Mode.NEW_DESTINATION && Files.exists(canonical, LinkOption.NOFOLLOW_LINKS)) {
                throw new StoreConflictException("The snapshot destination already exists; choose a new file");
            }
            if (mode == Mode.CREATE_IF_ABSENT && !Files.exists(canonical)) {
                Files.createFile(canonical);
                restrictPermissions(canonical);
            }
            DatabaseFileIdentity.Identity acquired = mode == Mode.NEW_DESTINATION ? null
                    : DatabaseFileIdentity.requireSingleLink(canonical);
            if (before != null && !before.equals(acquired)) {
                throw new StoreException("Database file identity changed while ownership was acquired");
            }
            return new DatabaseLease(canonical, channel, lock, acquired);
        } catch (IOException | RuntimeException e) {
            try { if (lock != null) lock.release(); } catch (IOException ignored) { }
            try { if (channel != null) channel.close(); } catch (IOException ignored) { }
            if (reservedPath != null && (channel == null || !channel.isOpen())) {
                JVM_OWNERS.remove(reservedPath);
            }
            if (e instanceof StoreException storeError) {
                throw storeError;
            }
            throw new StoreException("Cannot acquire the local database", e);
        }
    }

    static void restrictPermissions(Path path) throws IOException {
        if (Files.getFileStore(path).supportsFileAttributeView("posix")) {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
        } else {
            AclFileAttributeView acl = Files.getFileAttributeView(path, AclFileAttributeView.class);
            if (acl == null) throw new IOException("Private database file permissions are unavailable");
            var owner = acl.getOwner();
            acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(owner)
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
            if (!owner.equals(acl.getOwner()) || acl.getAcl().stream()
                    .anyMatch(entry -> entry.type() == AclEntryType.ALLOW && !entry.principal().equals(owner))) {
                throw new IOException("Private database owner ACL could not be verified");
            }
        }
    }

    Path database() {
        if (identity != null) {
            try { DatabaseFileIdentity.verify(database, identity); }
            catch (IOException error) { throw new StoreException("Database file identity could not be revalidated", error); }
        }
        return database;
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        IOException failure = null;
        try {
            if (lock.isValid()) lock.release();
        } catch (IOException e) {
            failure = e;
        }
        try {
            channel.close();
        } catch (IOException e) {
            if (failure == null) failure = e;
            else failure.addSuppressed(e);
        }
        if (!channel.isOpen()) {
            closed = true;
            JVM_OWNERS.remove(database);
        }
        if (failure != null) throw new StoreException("Cannot release database ownership", failure);
        // Keep the lock file. Deleting a lock inode permits a second owner to bypass an existing lock.
    }
}
