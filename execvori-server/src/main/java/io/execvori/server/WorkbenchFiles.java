package io.execvori.server;

import io.execvori.control.store.StoreException;
import io.execvori.storage.DatabaseFileIdentity;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Owner-private, authenticated local settings. The generated key never leaves this directory. */
final class WorkbenchFiles implements AutoCloseable {
    private static final byte[] MAGIC = {'E', 'X', 'P', 'C', 'F', 'G', '1', '4'};
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private static final SecureRandom RANDOM = new SecureRandom();
    private final Path directory;
    private final Path keyPath;
    private final Path dataPath;
    private final Path lockPath;
    private final FileChannel lockChannel;
    private final FileLock lease;
    private final DatabaseFileIdentity.Identity lockIdentity;
    private final DatabaseFileIdentity.Identity keyIdentity;
    private DatabaseFileIdentity.Identity dataIdentity;
    private byte[] dataHash;
    private final byte[] keyHash;
    private final SecretKeySpec key;
    private final Publisher publisher;
    private boolean uncertain;

    @FunctionalInterface
    interface Publisher { void publish(Path source, Path destination) throws IOException; }

    WorkbenchFiles(Path requested, byte[] initial) {
        this(requested, initial, (source, destination) -> Files.move(source, destination,
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING));
    }

    WorkbenchFiles(Path requested, byte[] initial, Publisher publisher) {
        this.publisher = java.util.Objects.requireNonNull(publisher);
        FileChannel opened = null;
        FileLock acquired = null;
        try {
            Path absolute = requested.toAbsolutePath().normalize();
            Path parent = absolute.getParent().toRealPath();
            directory = parent.resolve(absolute.getFileName());
            if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.getFileStore(parent).supportsFileAttributeView("posix")) {
                    Files.createDirectory(directory, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
                } else {
                    Files.createDirectory(directory);
                    restrict(directory, true);
                }
            }
            requireDirectory();
            keyPath = directory.resolve("settings.key");
            dataPath = directory.resolve("settings.bin");
            lockPath = directory.resolve("settings.lock");
            if (!Files.exists(lockPath, LinkOption.NOFOLLOW_LINKS)) create(lockPath, new byte[0]);
            verifyPrivate(lockPath, false);
            lockIdentity = DatabaseFileIdentity.requireSingleLink(lockPath);
            opened = FileChannel.open(lockPath, StandardOpenOption.READ, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            acquired = opened.tryLock();
            if (acquired == null) throw new IOException("Workbench settings are already open");
            DatabaseFileIdentity.verify(lockPath, lockIdentity);
            boolean hasKey = Files.exists(keyPath, LinkOption.NOFOLLOW_LINKS);
            boolean hasData = Files.exists(dataPath, LinkOption.NOFOLLOW_LINKS);
            if (hasKey != hasData) throw new IOException("Workbench key and encrypted settings must be recovered together");
            if (!hasKey) {
                byte[] generated = new byte[32];
                RANDOM.nextBytes(generated);
                create(keyPath, generated);
                Arrays.fill(generated, (byte) 0);
            }
            verifyPrivate(keyPath, false);
            keyIdentity = DatabaseFileIdentity.requireSingleLink(keyPath);
            byte[] keyBytes = readBounded(keyPath, 32);
            if (keyBytes.length != 32) throw new IOException("Invalid workbench key");
            DatabaseFileIdentity.verify(keyPath, keyIdentity);
            key = new SecretKeySpec(keyBytes, "AES");
            keyHash = hash(keyBytes);
            Arrays.fill(keyBytes, (byte) 0);
            lockChannel = opened;
            lease = acquired;
            if (hasData) {
                verifyPrivate(dataPath, false);
                dataIdentity = DatabaseFileIdentity.requireSingleLink(dataPath);
            } else {
                create(dataPath, encrypt(initial));
                dataIdentity = DatabaseFileIdentity.requireSingleLink(dataPath);
            }
            dataHash = hash(readBounded(dataPath, MAX_BYTES + 64));
            // Authentication must pass before an application can use an existing configuration.
            read();
        } catch (IOException | GeneralSecurityException | RuntimeException error) {
            if (acquired != null) try { acquired.release(); } catch (IOException ignored) { }
            if (opened != null) try { opened.close(); } catch (IOException ignored) { }
            throw new StoreException("The private workbench configuration could not be opened; preserve it for inspection.", error);
        }
    }

    synchronized byte[] read() {
        try {
            verifyOwnership();
            byte[] encoded = readBounded(dataPath, MAX_BYTES + 64);
            DatabaseFileIdentity.verify(dataPath, dataIdentity);
            if (encoded.length < MAGIC.length + 12 + 16 || !Arrays.equals(MAGIC, Arrays.copyOf(encoded, MAGIC.length))) {
                throw new IOException("Invalid encrypted workbench envelope");
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, encoded, MAGIC.length, 12));
            cipher.updateAAD(MAGIC);
            byte[] plain = cipher.doFinal(encoded, MAGIC.length + 12, encoded.length - MAGIC.length - 12);
            if (plain.length > MAX_BYTES) throw new IOException("Workbench configuration exceeds its bound");
            return plain;
        } catch (IOException | GeneralSecurityException error) {
            throw new StoreException("The encrypted workbench configuration failed verification.", error);
        }
    }

    synchronized void verify() {
        try { verifyOwnership(); }
        catch (IOException invalid) { throw new StoreException("Workbench settings changed or require inspection before configured execution.", invalid); }
    }

    Path directory() { return directory; }

    void requireSeparateWorkspace(Path workspace) {
        try {
            Path canonical = workspace.toRealPath();
            if (directory.startsWith(canonical) || canonical.startsWith(directory)) {
                throw new io.execvori.control.WorkspaceAuthorizationException("The workspace overlaps private application configuration");
            }
        } catch (IOException invalid) {
            throw new io.execvori.control.WorkspaceAuthorizationException("The workspace must be an accessible directory outside private application configuration");
        }
    }

    synchronized void write(byte[] plain) {
        Path temporary = directory.resolve("settings." + UUID.randomUUID() + ".tmp");
        boolean publicationAttempted = false;
        try {
            verifyOwnership();
            byte[] encrypted = encrypt(plain);
            create(temporary, encrypted);
            verifyOwnership();
            publicationAttempted = true;
            publisher.publish(temporary, dataPath);
            dataIdentity = DatabaseFileIdentity.requireSingleLink(dataPath);
            dataHash = hash(encrypted);
            verifyPrivate(dataPath, false);
        } catch (IOException | GeneralSecurityException | RuntimeException error) {
            uncertain |= publicationAttempted;
            throw new StoreException("Workbench settings could not be confirmed; preserve the files and restart before retrying an uncertain save.", error);
        } finally {
            try { Files.deleteIfExists(temporary); } catch (IOException ignored) { }
        }
    }

    private byte[] encrypt(byte[] plain) throws GeneralSecurityException, IOException {
        if (plain.length > MAX_BYTES) throw new IOException("Workbench configuration exceeds its bound");
        byte[] nonce = new byte[12];
        RANDOM.nextBytes(nonce);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
        cipher.updateAAD(MAGIC);
        byte[] encrypted = cipher.doFinal(plain);
        return ByteBuffer.allocate(MAGIC.length + nonce.length + encrypted.length).put(MAGIC).put(nonce).put(encrypted).array();
    }

    private void verifyOwnership() throws IOException {
        if (uncertain) throw new IOException("Workbench save outcome requires restart and inspection");
        if (!lease.isValid() || !lockChannel.isOpen()) throw new IOException("Workbench lease is closed");
        requireDirectory();
        verifyPrivate(lockPath, false);
        verifyPrivate(keyPath, false);
        verifyPrivate(dataPath, false);
        DatabaseFileIdentity.verify(lockPath, lockIdentity);
        DatabaseFileIdentity.verify(keyPath, keyIdentity);
        DatabaseFileIdentity.verify(dataPath, dataIdentity);
        if (!MessageDigest.isEqual(keyHash, hash(readBounded(keyPath, 32)))
                || !MessageDigest.isEqual(dataHash, hash(readBounded(dataPath, MAX_BYTES + 64)))) {
            throw new IOException("Workbench files changed outside the owning process");
        }
    }

    private void requireDirectory() throws IOException {
        if (!directory.equals(directory.toRealPath()) || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Workbench settings require a canonical private directory");
        }
        verifyPrivate(directory, true);
    }

    private static byte[] readBounded(Path path, int maximum) throws IOException {
        if (Files.size(path) > maximum) throw new IOException("Private file exceeds its bound");
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(maximum + 1);
            if (bytes.length > maximum) throw new IOException("Private file exceeds its bound");
            return bytes;
        }
    }

    private static byte[] hash(byte[] bytes) {
        try { return MessageDigest.getInstance("SHA-256").digest(bytes); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static void create(Path path, byte[] bytes) throws IOException {
        if (Files.getFileStore(path.getParent()).supportsFileAttributeView("posix")) {
            Files.createFile(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } else {
            Files.createFile(path);
            restrict(path, false);
        }
        try (FileChannel output = FileChannel.open(path, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) output.write(buffer);
            output.force(true);
        }
        DatabaseFileIdentity.requireSingleLink(path);
    }

    private static void restrict(Path path, boolean directory) throws IOException {
        AclFileAttributeView view = Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (view == null) throw new IOException("A private workbench directory requires owner ACL support");
        AclEntry owner = AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(view.getOwner())
                .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build();
        view.setAcl(List.of(owner));
    }

    private static void verifyPrivate(Path path, boolean directory) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (attributes.isSymbolicLink() || (directory ? !attributes.isDirectory() : !attributes.isRegularFile())) {
            throw new IOException("Workbench paths must be regular files/directories without links");
        }
        if (Files.getFileStore(path).supportsFileAttributeView("posix")) {
            if (Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS).stream().anyMatch(permission ->
                    permission.name().startsWith("GROUP_") || permission.name().startsWith("OTHERS_"))) {
                throw new IOException("Workbench settings require owner-only permissions");
            }
        } else {
            AclFileAttributeView view = Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (view == null) throw new IOException("Workbench settings require a verifiable owner ACL");
            var unsafe = EnumSet.of(AclEntryPermission.READ_DATA, AclEntryPermission.WRITE_DATA, AclEntryPermission.APPEND_DATA,
                    AclEntryPermission.WRITE_ACL, AclEntryPermission.WRITE_OWNER, AclEntryPermission.DELETE);
            for (AclEntry entry : view.getAcl()) {
                if (entry.type() == AclEntryType.ALLOW && !entry.principal().equals(view.getOwner())
                        && entry.permissions().stream().anyMatch(unsafe::contains)) {
                    throw new IOException("Workbench settings are accessible to another principal");
                }
            }
        }
    }

    @Override public synchronized void close() {
        try { lease.release(); } catch (IOException ignored) { }
        try { lockChannel.close(); } catch (IOException ignored) { }
    }
}
