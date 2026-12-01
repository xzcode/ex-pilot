import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.util.EnumSet;
import java.util.List;

/** Synthetic smoke setup only. Takes a file path, never its contents or a credential. */
public final class M8PrivateFile {
    public static void main(String[] args) throws IOException {
        if (args.length != 1) throw new IllegalArgumentException("Supply one temporary file path");
        Path path = Path.of(args[0]);
        if (!path.isAbsolute() || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("The fixture requires an existing absolute regular file without a final symlink");
        }
        AclFileAttributeView view = Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (view == null) throw new IOException("The fixture filesystem does not support file ACLs");
        var owner = view.getOwner();
        view.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(owner)
                .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
        if (!owner.equals(view.getOwner())) throw new IOException("Setting the fixture ACL changed its owner");
    }
}
