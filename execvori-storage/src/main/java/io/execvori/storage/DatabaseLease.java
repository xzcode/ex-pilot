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
import java.nio.file.attribute.PosixFilePermissions;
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
    private boolean closed;

    private DatabaseLease(Path database, FileChannel channel, FileLock lock) {
        this.database = database;
        this.channel = channel;
        this.lock = lock;
    }

    static DatabaseLease acquire(Path path) {
        Objects.requireNonNull(path, "dbPath");
        FileChannel channel = null;
        FileLock lock = null;
        Path reservedPath = null;
        try {
            Path requested = path.toAbsolutePath().normalize();
            Files.createDirectories(requested.getParent());
            Path canonical = Files.exists(requested) ? requested.toRealPath()
                    : requested.getParent().toRealPath().resolve(requested.getFileName());
            if (Files.isDirectory(canonical)) {
                throw new StoreException("The database path must be a file");
            }
            if (!JVM_OWNERS.add(canonical)) {
                throw new StoreConflictException("The database is already owned by another execution store");
            }
            reservedPath = canonical;
            Path lockPath = canonical.resolveSibling(canonical.getFileName() + ".lock");
            channel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            restrictPermissions(lockPath);
            try {
                lock = channel.tryLock();
            } catch (OverlappingFileLockException e) {
                throw new StoreConflictException("The database is already owned by another execution store", e);
            }
            if (lock == null) {
                throw new StoreConflictException("The database is already owned by another process");
            }
            if (!Files.exists(canonical)) {
                Files.createFile(canonical);
            }
            restrictPermissions(canonical);
            return new DatabaseLease(canonical, channel, lock);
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

    private static void restrictPermissions(Path path) throws IOException {
        if (Files.getFileStore(path).supportsFileAttributeView("posix")) {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
        }
    }

    Path database() {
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
