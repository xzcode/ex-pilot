package io.execvori.server;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class ExAgentPropertiesTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner().withUserConfiguration(Binding.class);
    @Test void hostBindingIsDisabledByDefaultAndOnlyCarriesTheCredentialName() {
        context.run(application -> {
            assertThat(application).hasNotFailed();
            var options = application.getBean(ExAgentProperties.class).options();
            assertThat(options.enabled()).isFalse();
            assertThat(options.tokenEnvironment()).isEqualTo("EX_AGENT_SERVICE_TOKEN");
        });
        context.withPropertyValues("execvori.ex-agent.enabled=true", "execvori.ex-agent.connection=fixture",
                "execvori.ex-agent.profile=office", "execvori.ex-agent.endpoint=http://127.0.0.1:8128/")
                .run(application -> {
                    assertThat(application).hasNotFailed();
                    var options = application.getBean(ExAgentProperties.class).options();
                    assertThat(options.enabled()).isTrue(); assertThat(options.profile()).isEqualTo("office");
                    assertThat(options.connection()).isEqualTo("fixture");
                });
    }
    @Test void networkDestinationCannotBeChangedToAnExternalService() {
        context.withPropertyValues("execvori.ex-agent.endpoint=https://example.invalid/")
                .run(application -> assertThat(application).hasFailed());
    }
    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(ExAgentProperties.class)
    static class Binding { }
}
