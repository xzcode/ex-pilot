package io.execvori.storage;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.win32.StdCallLibrary;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;

/**
 * A database pathname must identify one regular file with exactly one link. A second hard link
 * would use a different SQLite WAL/SHM basename and bypass the companion application lease.
 */
public final class DatabaseFileIdentity {
    private DatabaseFileIdentity() { }

    public record Identity(Object fileKey) {
        public Identity { Objects.requireNonNull(fileKey, "fileKey"); }
    }

    public static Identity requireSingleLink(Path path) throws IOException {
        if (path.getFileSystem().supportedFileAttributeViews().contains("unix")) {
            var attributes = Files.readAttributes(path, "unix:fileKey,nlink,isRegularFile", LinkOption.NOFOLLOW_LINKS);
            if (!Boolean.TRUE.equals(attributes.get("isRegularFile")) || attributes.get("fileKey") == null) {
                throw new IOException("Database file identity is unavailable or is not a regular file");
            }
            Object links = attributes.get("nlink");
            if (!(links instanceof Number count)) throw new IOException("Database link count is unavailable");
            requireOne(count.longValue());
            return new Identity(attributes.get("fileKey"));
        }
        if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) {
            return windowsIdentity(path);
        }
        throw new IOException("This filesystem cannot verify the execution database link count");
    }

    public static void verify(Path path, Identity expected) throws IOException {
        if (!expected.equals(requireSingleLink(path))) throw new IOException("Database file identity changed after ownership was acquired");
    }

    private static void requireOne(long links) throws IOException {
        if (links != 1) throw new IOException("Hard-linked or unverifiable database files are unsupported; use one original database path");
    }

    private static Identity windowsIdentity(Path path) throws IOException {
        try {
            Kernel32 api = Windows.KERNEL32;
            // Zero requested data access: only query metadata. Sharing permits the real owner to
            // keep running, while OPEN_REPARSE_POINT makes a replaced final link explicit.
            Pointer handle = api.CreateFileW(new WString(windowsPath(path)), 0, 0x1 | 0x2 | 0x4,
                    null, 3, 0x00200000, null);
            long value = handle == null ? 0 : Pointer.nativeValue(handle);
            if (handle == null || value == (Native.POINTER_SIZE == 8 ? -1L : 0xffffffffL)) {
                throw new IOException("Cannot open database identity handle (Windows error " + Native.getLastError() + ")");
            }
            try (Memory information = new Memory(52)) {
                information.clear();
                if (!api.GetFileInformationByHandle(handle, information)) {
                    throw new IOException("Cannot verify database link count (Windows error " + Native.getLastError() + ")");
                }
                // BY_HANDLE_FILE_INFORMATION contains thirteen DWORDs; nNumberOfLinks is at 40.
                int attributes = information.getInt(0);
                if ((attributes & (0x10 | 0x400)) != 0) {
                    throw new IOException("Database identity requires a regular file without reparse points");
                }
                requireOne(Integer.toUnsignedLong(information.getInt(40)));
                int volume = information.getInt(28), high = information.getInt(44), low = information.getInt(48);
                if (high == 0 && low == 0) throw new IOException("Windows did not provide a stable database file identifier");
                return new Identity(new WindowsFileKey(volume, high, low));
            } finally {
                if (!api.CloseHandle(handle)) {
                    throw new IOException("Cannot close database identity handle (Windows error " + Native.getLastError() + ")");
                }
            }
        } catch (LinkageError | RuntimeException error) {
            throw new IOException("Windows database file identity verification is unavailable", error);
        }
    }

    private record WindowsFileKey(int volumeSerial, int indexHigh, int indexLow) { }

    private static String windowsPath(Path path) {
        String value = path.toAbsolutePath().toString();
        if (value.startsWith("\\\\?\\")) return value;
        return value.startsWith("\\\\") ? "\\\\?\\UNC\\" + value.substring(2) : "\\\\?\\" + value;
    }

    private static final class Windows {
        private static final Kernel32 KERNEL32 = Native.load("kernel32", Kernel32.class);
    }

    public interface Kernel32 extends StdCallLibrary {
        Pointer CreateFileW(WString name, int desiredAccess, int shareMode, Pointer securityAttributes,
                            int disposition, int flags, Pointer template);
        boolean GetFileInformationByHandle(Pointer handle, Pointer information);
        boolean CloseHandle(Pointer handle);
    }
}
