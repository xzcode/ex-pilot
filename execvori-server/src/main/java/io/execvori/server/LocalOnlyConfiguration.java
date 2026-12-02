package io.execvori.server;

import java.net.InetAddress;
import org.springframework.boot.autoconfigure.web.ServerProperties;
import org.springframework.boot.web.reactive.server.ConfigurableReactiveWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** Prevents configuration overrides from exposing the unauthenticated local API. */
@Configuration(proxyBeanMethods = false)
class LocalOnlyConfiguration {
    @Bean
    WebServerFactoryCustomizer<ConfigurableReactiveWebServerFactory> loopbackOnly(
            ServerProperties server, Environment environment) {
        InetAddress address = server.getAddress();
        requireLoopback(address, environment.getProperty("management.server.port"));
        return factory -> factory.setAddress(address);
    }

    static void requireLoopback(InetAddress address, String managementPort) {
        if (address == null || !address.isLoopbackAddress()) {
            throw new IllegalStateException(
                    "The local management API requires a loopback server.address (127.0.0.1 or ::1); Worker transport uses its separate authenticated listener.");
        }
        if (managementPort != null) {
            throw new IllegalStateException(
                    "The local API does not support management.server.port; health uses the same loopback listener.");
        }
    }
}
