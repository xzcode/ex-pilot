package io.execvori.server;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Set;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/** Private PKCS12 identity for the independently configured human listener. */
final class RemoteAccessTls {
    private RemoteAccessTls() { }
    record Identity(SSLContext context, String certificateSha256) { }

    static Identity load(RemoteAccessProperties settings) throws Exception {
        Path keyStoreFile = Path.of(settings.keyStore()).toAbsolutePath().normalize();
        Path passwordFile = Path.of(settings.keyStorePasswordFile()).toAbsolutePath().normalize();
        requirePrivateFile(keyStoreFile, 16 * 1024 * 1024);
        requirePrivateFile(passwordFile, 4096);
        byte[] passwordBytes;
        try (InputStream input = Files.newInputStream(passwordFile, LinkOption.NOFOLLOW_LINKS)) {
            passwordBytes = input.readNBytes(4097);
        }
        if (passwordBytes.length == 0 || passwordBytes.length > 4096) throw new IllegalArgumentException("Invalid TLS password file");
        char[] password = null;
        try {
            var decoded = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(passwordBytes));
            int length = decoded.remaining();
            if (length > 0 && decoded.get(length - 1) == '\n') --length;
            if (length > 0 && decoded.get(length - 1) == '\r') --length;
            if (length == 0) throw new IllegalArgumentException("An empty TLS password is not supported");
            password = new char[length];
            decoded.get(password);
            if (decoded.hasArray()) Arrays.fill(decoded.array(), '\0');
            KeyStore keyStore = KeyStore.getInstance("PKCS12");
            try (InputStream input = Files.newInputStream(keyStoreFile, LinkOption.NOFOLLOW_LINKS)) {
                keyStore.load(input, password);
            }
            X509Certificate certificate = null;
            var aliases = keyStore.aliases();
            while (aliases.hasMoreElements()) {
                String alias = aliases.nextElement();
                if (!keyStore.isKeyEntry(alias)) continue;
                if (certificate != null || !(keyStore.getCertificate(alias) instanceof X509Certificate leaf)) {
                    throw new IllegalArgumentException("The TLS key store must contain exactly one certificate identity");
                }
                if (!(keyStore.getKey(alias, password) instanceof java.security.PrivateKey)) {
                    throw new IllegalArgumentException("The TLS identity requires a private key");
                }
                leaf.checkValidity();
                certificate = leaf;
            }
            if (certificate == null) throw new IllegalArgumentException("The TLS key store has no certificate identity");
            KeyManagerFactory manager = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            manager.init(keyStore, password);
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(manager.getKeyManagers(), null, null);
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded()));
            return new Identity(context, digest);
        } finally {
            Arrays.fill(passwordBytes, (byte) 0);
            if (password != null) Arrays.fill(password, '\0');
        }
    }

    private static void requirePrivateFile(Path path, long maximum) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > maximum) {
            throw new IllegalArgumentException("TLS inputs must be bounded regular files without a symlink final component");
        }
        if (Files.getFileStore(path).supportsFileAttributeView("posix")) {
            Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS);
            if (permissions.contains(PosixFilePermission.GROUP_READ) || permissions.contains(PosixFilePermission.GROUP_WRITE)
                    || permissions.contains(PosixFilePermission.GROUP_EXECUTE) || permissions.contains(PosixFilePermission.OTHERS_READ)
                    || permissions.contains(PosixFilePermission.OTHERS_WRITE) || permissions.contains(PosixFilePermission.OTHERS_EXECUTE)) {
                throw new IllegalArgumentException("TLS files require owner-only permissions");
            }
        } else {
            AclFileAttributeView view = Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (view == null) throw new IllegalArgumentException("TLS files require POSIX permissions or an owner ACL");
            var owner = view.getOwner();
            Set<AclEntryPermission> sensitive = Set.of(AclEntryPermission.READ_DATA, AclEntryPermission.WRITE_DATA,
                    AclEntryPermission.APPEND_DATA, AclEntryPermission.WRITE_ACL, AclEntryPermission.WRITE_OWNER,
                    AclEntryPermission.DELETE);
            for (var entry : view.getAcl()) {
                if (entry.type() == AclEntryType.ALLOW && !entry.principal().equals(owner)
                        && entry.permissions().stream().anyMatch(sensitive::contains)) {
                    throw new IllegalArgumentException("TLS files require an owner-only ACL");
                }
            }
        }
    }

}
