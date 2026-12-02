package io.execvori.server;

import java.net.InetAddress;
import java.net.UnknownHostException;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Operator-only transport settings. The existing browser/management listener stays loopback-only. */
@ConfigurationProperties(prefix = "execvori.remote")
public record RemoteWorkerProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("127.0.0.1") String address,
        @DefaultValue("7830") int port,
        @DefaultValue("false") boolean allowLoopbackHttp,
        @DefaultValue("") String keyStore,
        @DefaultValue("") String keyStorePasswordFile,
        @DefaultValue("30") int leaseSeconds) {
    public RemoteWorkerProperties {
        if (address == null || address.isBlank()) {
            throw new IllegalArgumentException("execvori.remote.address requires a numeric IP address");
        }
        InetAddress bound = numericAddress(address);
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("execvori.remote.port must be between 0 and 65535");
        }
        if (leaseSeconds < 5 || leaseSeconds > 300) {
            throw new IllegalArgumentException("execvori.remote.lease-seconds must be between 5 and 300");
        }
        keyStore = keyStore == null ? "" : keyStore;
        keyStorePasswordFile = keyStorePasswordFile == null ? "" : keyStorePasswordFile;
        if (allowLoopbackHttp && !bound.isLoopbackAddress()) {
            throw new IllegalArgumentException("Worker HTTP fixtures require a numeric loopback bind address");
        }
        if (allowLoopbackHttp && (!keyStore.isBlank() || !keyStorePasswordFile.isBlank())) {
            throw new IllegalArgumentException("Worker HTTP fixtures cannot silently ignore TLS configuration");
        }
        if (enabled && !allowLoopbackHttp && (keyStore.isBlank() || keyStorePasswordFile.isBlank())) {
            throw new IllegalArgumentException("The Worker listener requires a PKCS12 key store and its password file");
        }
    }

    public static RemoteWorkerProperties disabled() {
        return new RemoteWorkerProperties(false, "127.0.0.1", 7830, false, "", "", 30);
    }

    public InetAddress bindAddress() {
        return numericAddress(address);
    }

    static InetAddress numericAddress(String value) {
        if (value == null || !(value.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}")
                || (value.contains(":") && value.matches("[0-9a-fA-F:]+")))) {
            throw new IllegalArgumentException("Worker bind addresses must be numeric IPv4 or IPv6 addresses");
        }
        try {
            return InetAddress.getByName(value);
        } catch (UnknownHostException invalid) {
            throw new IllegalArgumentException("The Worker bind address is invalid");
        }
    }
}
