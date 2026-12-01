package io.execvori.server;

import java.net.InetAddress;
import java.net.URI;
import java.util.Locale;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Human-device access has its own reviewed HTTPS origin and never broadens the local listener. */
@ConfigurationProperties(prefix = "execvori.access")
public record RemoteAccessProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("127.0.0.1") String address,
        @DefaultValue("7840") int port,
        @DefaultValue("") String origin,
        @DefaultValue("") String keyStore,
        @DefaultValue("") String keyStorePasswordFile) {
    public RemoteAccessProperties {
        RemoteWorkerProperties.numericAddress(address);
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("execvori.access.port must be between 1 and 65535");
        }
        origin = origin == null ? "" : origin;
        keyStore = keyStore == null ? "" : keyStore;
        keyStorePasswordFile = keyStorePasswordFile == null ? "" : keyStorePasswordFile;
        if (!origin.isEmpty()) validateOrigin(origin);
        if (enabled && (origin.isEmpty() || keyStore.isBlank() || keyStorePasswordFile.isBlank())) {
            throw new IllegalArgumentException("Human access requires an exact HTTPS origin, PKCS12 identity and private password file");
        }
    }

    public static RemoteAccessProperties disabled() {
        return new RemoteAccessProperties(false, "127.0.0.1", 7840, "", "", "");
    }

    public InetAddress bindAddress() { return RemoteWorkerProperties.numericAddress(address); }

    public String authority() { return origin.isEmpty() ? "" : URI.create(origin).getRawAuthority(); }

    static void validateOrigin(String value) {
        try {
            URI parsed = URI.create(value);
            if (!"https".equals(parsed.getScheme()) || parsed.getHost() == null || parsed.getUserInfo() != null
                    || parsed.getRawQuery() != null || parsed.getRawFragment() != null
                    || (parsed.getRawPath() != null && !parsed.getRawPath().isEmpty())
                    || parsed.getPort() == 0 || parsed.getPort() > 65535 || parsed.getPort() == 443
                    || value.length() > 320 || !value.equals(value.toLowerCase(Locale.ROOT))
                    || !value.equals("https://" + parsed.getHost() + (parsed.getPort() < 0 ? "" : ":" + parsed.getPort()))) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Human access origin must be a canonical HTTPS origin without path, credentials or default port");
        }
    }
}
