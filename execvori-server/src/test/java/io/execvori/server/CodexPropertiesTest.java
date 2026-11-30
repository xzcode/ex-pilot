package io.execvori.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class CodexPropertiesTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner().withUserConfiguration(Binding.class);

    @Test
    void operatorArgumentListPreservesSpacesAndDisabledDefaults() {
        context.withPropertyValues("execvori.codex.arguments[0]=/path with spaces/fixture.py",
                "execvori.codex.arguments[1]=--mode=test").run(application -> {
                    assertThat(application).hasNotFailed();
                    CodexProperties properties = application.getBean(CodexProperties.class);
                    assertThat(properties.enabled()).isFalse();
                    assertThat(properties.arguments()).isEqualTo(List.of("/path with spaces/fixture.py", "--mode=test"));
                    assertThat(properties.startupTimeoutSeconds()).isEqualTo(20);
                    assertThat(properties.runTimeoutSeconds()).isEqualTo(300);
                    assertThat(properties.maxOutputChars()).isEqualTo(65536);
                    assertThat(properties.options().model()).isNull();
                });
    }

    @Test
    void invalidResourceBoundsPreventStartup() {
        for (String property : List.of("execvori.codex.startup-timeout-seconds=0",
                "execvori.codex.run-timeout-seconds=86401", "execvori.codex.max-output-chars=100")) {
            context.withPropertyValues(property).run(application -> assertThat(application).hasFailed());
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(CodexProperties.class)
    static class Binding {}
}
