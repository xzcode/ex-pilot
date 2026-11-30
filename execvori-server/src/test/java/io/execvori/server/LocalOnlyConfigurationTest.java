package io.execvori.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.InetAddress;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.web.ServerProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class LocalOnlyConfigurationTest {
    @Test
    void ipv4AndIpv6LoopbackAreAllowedButWildcardAndLanAreRejected() throws Exception {
        for (String address : new String[] {"127.0.0.1", "::1"}) {
            InetAddress resolved = InetAddress.getByName(address);
            assertDoesNotThrow(() -> LocalOnlyConfiguration.requireLoopback(resolved, null));
        }
        for (String address : new String[] {"0.0.0.0", "::", "192.168.1.2"}) {
            InetAddress resolved = InetAddress.getByName(address);
            assertThrows(IllegalStateException.class, () -> LocalOnlyConfiguration.requireLoopback(resolved, null));
        }
        assertThrows(IllegalStateException.class, () -> LocalOnlyConfiguration.requireLoopback(null, null));
    }

    @Test
    void nonLoopbackConfigurationPreventsContextStartup() throws Exception {
        ServerProperties properties = new ServerProperties();
        properties.setAddress(InetAddress.getByName("0.0.0.0"));
        new ApplicationContextRunner().withUserConfiguration(LocalOnlyConfiguration.class)
                .withBean(ServerProperties.class, () -> properties).run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(IllegalStateException.class)
                            .hasStackTraceContaining("M0 requires a loopback server.address");
                });
    }

    @Test
    void separateManagementPortCannotBypassLoopbackRequirement() throws Exception {
        ServerProperties properties = new ServerProperties();
        properties.setAddress(InetAddress.getByName("127.0.0.1"));
        new ApplicationContextRunner().withUserConfiguration(LocalOnlyConfiguration.class)
                .withBean(ServerProperties.class, () -> properties)
                .withPropertyValues("management.server.port=7821", "management.server.address=0.0.0.0")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(IllegalStateException.class)
                            .hasStackTraceContaining("M0 does not support management.server.port");
                });
    }
}
