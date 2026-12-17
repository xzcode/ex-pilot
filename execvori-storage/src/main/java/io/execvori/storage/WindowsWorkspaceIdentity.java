package io.execvori.storage;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.win32.StdCallLibrary;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;

/**
 * Windows local-directory identity. A path or creation time alone is not ownership.
 * Query a non-following metadata handle and use the full 128-bit FILE_ID_INFO,
 * volume serial and creation time. Fail closed on unavailable/reparse/network paths.
 */
final class WindowsWorkspaceIdentity {
    private WindowsWorkspaceIdentity() { }
    private static final int FILE_ATTRIBUTE_DIRECTORY=0x10, FILE_ATTRIBUTE_REPARSE_POINT=0x400;
    private static final int FILE_FLAG_BACKUP_SEMANTICS=0x02000000, FILE_FLAG_OPEN_REPARSE_POINT=0x00200000;
    private static final int FILE_ID_INFO_CLASS=18, DRIVE_FIXED=3;
    record Identity(long volume, String fileId, long creationTime) { }

    static Identity read(Path root) throws IOException {
        if (!System.getProperty("os.name","").startsWith("Windows"))
            throw new IOException("Windows directory identity unavailable on this host");
        if (root==null||!root.isAbsolute()||root.getParent()==null||!root.normalize().equals(root)
                ||!root.equals(root.toRealPath())||root.getRoot()==null
                ||!root.getRoot().toString().matches("[A-Za-z]:\\\\"))
            throw new IOException("A canonical local non-root Windows workspace is required");
        try {
            Kernel32 api=Holder.API;
            if(api.GetDriveTypeW(new WString(root.getRoot().toString()))!=DRIVE_FIXED)
                throw new IOException("Network or non-fixed drive workspaces are unsupported for terminal identity");
            // Check every path component, not just the final directory. A junction must
            // not make an apparently local path silently refer to another workspace.
            Path component=root.getRoot();
            Identity result=null;
            for(Path part:root){
                component=component.resolve(part);
                result=query(api,component);
            }
            if(result==null||!root.equals(root.toRealPath())||!Files.isDirectory(root))
                throw new IOException("Workspace identity changed");
            return result;
        } catch(LinkageError|RuntimeException failed) {
            throw new IOException("Windows directory identity verification unavailable",failed);
        }
    }

    private static Identity query(Kernel32 api,Path path) throws IOException {
        Pointer handle=api.CreateFileW(new WString("\\\\?\\"+path),0,7,null,3,
                FILE_FLAG_BACKUP_SEMANTICS|FILE_FLAG_OPEN_REPARSE_POINT,null);
        if(handle==null||Pointer.nativeValue(handle)==(Native.POINTER_SIZE==8?-1L:0xffffffffL))
            throw new IOException("Windows directory metadata handle unavailable");
        try(Memory info=new Memory(52);Memory id=new Memory(24)){
            info.clear();id.clear();
            if(!api.GetFileInformationByHandle(handle,info))
                throw new IOException("Windows directory metadata unavailable");
            int attributes=info.getInt(0);
            if((attributes&FILE_ATTRIBUTE_DIRECTORY)==0||(attributes&FILE_ATTRIBUTE_REPARSE_POINT)!=0)
                throw new IOException("Directory identity requires a non-reparse directory");
            if(!api.GetFileInformationByHandleEx(handle,FILE_ID_INFO_CLASS,id,24))
                throw new IOException("Windows 128-bit directory identifier unavailable");
            String fileId=HexFormat.of().formatHex(id.getByteArray(8,16));
            long created=Integer.toUnsignedLong(info.getInt(4)) | (Integer.toUnsignedLong(info.getInt(8))<<32);
            if(fileId.equals("0".repeat(32))||created==0)
                throw new IOException("Windows directory identity is incomplete");
            return new Identity(id.getLong(0),fileId,created);
        } finally {
            if(!api.CloseHandle(handle))throw new IOException("Windows directory identity handle close failed");
        }
    }
    private static final class Holder { static final Kernel32 API=Native.load("kernel32",Kernel32.class); }
    public interface Kernel32 extends StdCallLibrary {
        int GetDriveTypeW(WString root);
        Pointer CreateFileW(WString name,int access,int share,Pointer security,int disposition,int flags,Pointer template);
        boolean GetFileInformationByHandle(Pointer handle,Pointer info);
        boolean GetFileInformationByHandleEx(Pointer handle,int infoClass,Pointer info,int bytes);
        boolean CloseHandle(Pointer handle);
    }
}
