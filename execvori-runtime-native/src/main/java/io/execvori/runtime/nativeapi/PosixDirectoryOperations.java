package io.execvori.runtime.nativeapi;

import com.sun.jna.Function;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Platform;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Narrow POSIX operations absent from SecureDirectoryStream.
 * No path-based mkdir, overwrite-capable rename, shell or compatibility fallback.
 * Supported ABI: Linux glibc x86-64 and Darwin LP64 (x86-64/arm64).
 */
final class PosixDirectoryOperations implements AutoCloseable {
    private final Abi abi;
    private final NativeLibrary libc;
    private final int fd;
    private boolean closed;

    private enum Abi { LINUX_X64, DARWIN_X64, DARWIN_ARM64 }

    private static Abi abi() {
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        boolean x64 = arch.equals("amd64") || arch.equals("x86_64");
        if (Native.POINTER_SIZE != 8) return null;
        if (Platform.isLinux() && x64) return Abi.LINUX_X64;
        if (Platform.isMac() && x64) return Abi.DARWIN_X64;
        if (Platform.isMac() && (arch.equals("aarch64") || arch.equals("arm64"))) return Abi.DARWIN_ARM64;
        return null;
    }

    static boolean supported() {
        try {
            Abi abi = abi();
            if (abi == null) return false;
            NativeLibrary library = NativeLibrary.getInstance(Platform.C_LIBRARY_NAME);
            library.getFunction("openat");
            library.getFunction("close");
            library.getFunction(statSymbol(abi));
            library.getFunction("mkdirat");
            library.getFunction(abi == Abi.LINUX_X64 ? "renameat2" : "renameatx_np");
            return true;
        } catch (LinkageError | RuntimeException unavailable) { return false; }
    }

    private PosixDirectoryOperations(Abi abi, NativeLibrary libc, int fd) {
        this.abi = abi;
        this.libc = libc;
        this.fd = fd;
    }

    private static String statSymbol(Abi abi) {
        return abi == Abi.DARWIN_X64 ? "fstat$INODE64" : "fstat";
    }

    static PosixDirectoryOperations open(Path canonical, Object expectedFileKey) throws IOException {
        if (!canonical.isAbsolute() || !canonical.equals(canonical.normalize()) || expectedFileKey == null)
            throw new IOException("Canonical directory identity is required");
        Abi abi;
        NativeLibrary library;
        try {
            abi = abi();
            if (abi == null || !supported()) throw new IOException("Native directory operations are unavailable on this platform");
            library = NativeLibrary.getInstance(Platform.C_LIBRARY_NAME);
        } catch (LinkageError | RuntimeException unavailable) {
            throw new IOException("Native directory operations are unavailable", unavailable);
        }
        // Linux UAPI fcntl.h and Darwin sys/fcntl.h. All components must be real directories.
        int flags = abi == Abi.LINUX_X64 ? (1 << 16) | (1 << 17) | (1 << 19) : 0x00100000 | 0x00000100 | 0x01000000;
        int current = -1;
        try {
            Function openat = library.getFunction("openat");
            int cwd = abi == Abi.LINUX_X64 ? -100 : -2;
            current = openat.invokeInt(new Object[]{cwd, cString(canonical.getRoot().toString()), flags});
            if (current < 0) throw failure("Cannot open filesystem root", Native.getLastError(), null);
            for (Path part : canonical) {
                int next = openat.invokeInt(new Object[]{current, cString(part.toString()), flags});
                if (next < 0) throw failure("Cannot open verified directory component", Native.getLastError(), null);
                int previous = current;
                current = next;
                if (library.getFunction("close").invokeInt(new Object[]{previous}) != 0)
                    throw new IOException("Cannot close previous directory descriptor");
            }
            PosixDirectoryOperations result = new PosixDirectoryOperations(abi, library, current);
            result.verify(canonical, expectedFileKey);
            current = -1;
            return result;
        } catch (LinkageError | RuntimeException unavailable) {
            throw new IOException("Native directory open failed closed", unavailable);
        } finally {
            if (current >= 0) library.getFunction("close").invokeInt(new Object[]{current});
        }
    }

    void verify(Path canonical, Object expectedFileKey) throws IOException {
        if (closed) throw new IOException("Directory descriptor is closed");
        Map<String,Object> attributes = Files.readAttributes(canonical, "unix:dev,ino,fileKey,isDirectory", LinkOption.NOFOLLOW_LINKS);
        if (!Boolean.TRUE.equals(attributes.get("isDirectory")) || !Objects.equals(expectedFileKey, attributes.get("fileKey"))
                || !(attributes.get("dev") instanceof Number dev) || !(attributes.get("ino") instanceof Number ino))
            throw new IOException("Directory identity changed or is unavailable");
        try (Memory buffer = new Memory(512)) {
            buffer.clear();
            int result = libc.getFunction(statSymbol(abi)).invokeInt(new Object[]{fd, buffer});
            if (result != 0) throw failure("Cannot inspect native directory descriptor", Native.getLastError(), null);
            // glibc x86-64 struct stat: dev@0, ino@8, mode@24.
            // Darwin 64-bit-inode stat: dev_t@0, mode_t@4, ino64_t@8.
            long actualDev = abi == Abi.LINUX_X64 ? buffer.getLong(0) : Integer.toUnsignedLong(buffer.getInt(0));
            long expectedDev = abi == Abi.LINUX_X64 ? dev.longValue() : Integer.toUnsignedLong(dev.intValue());
            int mode = abi == Abi.LINUX_X64 ? buffer.getInt(24) : Short.toUnsignedInt(buffer.getShort(4));
            if (actualDev != expectedDev || buffer.getLong(8) != ino.longValue() || (mode & 0170000) != 0040000)
                throw new IOException("Native directory descriptor does not match the reviewed directory");
        } catch (LinkageError | RuntimeException unavailable) {
            throw new IOException("Native directory identity verification failed", unavailable);
        }
    }

    void mkdir(String name) throws IOException {
        leaf(name);
        if (closed) throw new IOException("Directory descriptor is closed");
        try {
            int result = libc.getFunction("mkdirat").invokeInt(new Object[]{fd, cString(name), 0700});
            if (result != 0) throw failure("Directory creation refused", Native.getLastError(), name);
        } catch (LinkageError | RuntimeException unavailable) {
            throw new IOException("Native directory creation unavailable", unavailable);
        }
    }

    void renameExclusive(String from, String to) throws IOException {
        leaf(from); leaf(to);
        if (closed || from.equals(to)) throw new IOException("A distinct destination name is required");
        try {
            // RENAME_NOREPLACE (Linux) and RENAME_EXCL (Darwin); never use plain renameat.
            Function rename = libc.getFunction(abi == Abi.LINUX_X64 ? "renameat2" : "renameatx_np");
            int result = rename.invokeInt(new Object[]{fd, cString(from), fd, cString(to), abi == Abi.LINUX_X64 ? 1 : 4});
            if (result != 0) throw failure("Exclusive rename refused", Native.getLastError(), to);
        } catch (LinkageError | RuntimeException unavailable) {
            throw new IOException("Exclusive native rename unavailable", unavailable);
        }
    }

    private static IOException failure(String message, int errno, String name) {
        if (errno == 17 && name != null) return new FileAlreadyExistsException(name);
        return new IOException(message + " (errno " + errno + ")");
    }

    private static void leaf(String value) throws IOException {
        if (value == null || value.isBlank() || value.equals(".") || value.equals("..") || value.indexOf('/') >= 0
                || value.indexOf('\\') >= 0 || value.indexOf('\0') >= 0)
            throw new IOException("A single ordinary directory entry is required");
    }

    private static byte[] cString(String value) throws IOException {
        if (value.indexOf('\0') >= 0) throw new IOException("Invalid native path");
        ByteBuffer bytes = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(value));
        byte[] result = new byte[bytes.remaining() + 1];
        bytes.get(result, 0, result.length - 1);
        return result;
    }

    @Override public void close() throws IOException {
        if (!closed) {
            closed = true;
            if (libc.getFunction("close").invokeInt(new Object[]{fd}) != 0)
                throw new IOException("Directory descriptor close was not confirmed");
        }
    }
}
