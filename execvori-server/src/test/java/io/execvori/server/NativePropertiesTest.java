package io.execvori.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class NativePropertiesTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner().withUserConfiguration(Binding.class);

    @Test
    void disabledDefaultsStoreOnlyACredentialEnvironmentNameAndNoCommands() {
        context.run(application -> {
            assertThat(application).hasNotFailed();
            var options = application.getBean(NativeProperties.class).options();
            assertThat(options.enabled()).isFalse();
            assertThat(options.endpoint()).isEqualTo(URI.create("https://api.openai.com/v1/chat/completions"));
            assertThat(options.model()).isEmpty();
            assertThat(options.apiKeyEnvironment()).isEqualTo("EX_NATIVE_API_KEY");
            assertThat(options.allowLoopbackHttp()).isFalse();
            assertThat(options.requestTimeout()).isEqualTo(Duration.ofSeconds(30));
            assertThat(options.runTimeout()).isEqualTo(Duration.ofSeconds(300));
            assertThat(options.commandTimeout()).isEqualTo(Duration.ofSeconds(60));
            assertThat(options.maxTurns()).isEqualTo(8);
            assertThat(options.maxToolCalls()).isEqualTo(24);
            assertThat(options.maxReportedTokens()).isEqualTo(100000);
            assertThat(options.maxCompletionTokens()).isEqualTo(4096);
            assertThat(options.maxRequestBytes()).isEqualTo(1048576);
            assertThat(options.maxResponseBytes()).isEqualTo(2097152);
            assertThat(options.maxOutputChars()).isEqualTo(65536);
            assertThat(options.maxFileBytes()).isEqualTo(16384);
            assertThat(options.maxContextBytes()).isEqualTo(262144);
            assertThat(options.commands()).isEmpty();
        });
    }

    @Test
    void explicitLoopbackFixtureAndNamedArgumentListsBindWithoutShellSplitting() {
        String java = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").toLowerCase().contains("win") ? "java.exe" : "java").toString();
        context.withPropertyValues("execvori.native-api.enabled=true", "execvori.native-api.model=fixture",
                "execvori.native-api.endpoint=http://127.0.0.1:18472/v1/chat/completions",
                "execvori.native-api.allow-loopback-http=true", "execvori.native-api.api-key-environment=",
                "execvori.native-api.commands.verify[0]=" + java,
                "execvori.native-api.commands.verify[1]=/path with spaces/fixture.java",
                "execvori.native-api.commands.verify[2]=--mode=test",
                "execvori.native-api.max-turns=3", "execvori.native-api.max-tool-calls=4")
                .run(application -> {
                    assertThat(application).hasNotFailed();
                    var options = application.getBean(NativeProperties.class).options();
                    assertThat(options.enabled()).isTrue();
                    assertThat(options.allowLoopbackHttp()).isTrue();
                    assertThat(options.apiKeyEnvironment()).isEmpty();
                    assertThat(options.model()).isEqualTo("fixture");
                    assertThat(options.commands().get("verify"))
                            .isEqualTo(List.of(java, "/path with spaces/fixture.java", "--mode=test"));
                    assertThat(options.maxTurns()).isEqualTo(3);
                    assertThat(options.maxToolCalls()).isEqualTo(4);
                });
    }

    @Test
    void invalidBoundariesPreventStartupEvenForADisabledProfile() {
        for (String property : List.of("request-timeout-seconds=0", "run-timeout-seconds=0",
                "command-timeout-seconds=0", "max-turns=0", "max-tool-calls=0", "max-reported-tokens=0",
                "max-completion-tokens=0", "max-request-bytes=0", "max-response-bytes=0",
                "max-output-chars=0", "max-file-bytes=0", "max-context-bytes=0",
                "max-context-bytes=1048577", "api-key-environment=not an environment name")) {
            context.withPropertyValues("execvori.native-api." + property)
                    .run(application -> assertThat(application).hasFailed());
        }
    }

    @Test
    void enablingWithoutModelAndNonlocalHttpDestinationsAreRejected() {
        context.withPropertyValues("execvori.native-api.enabled=true")
                .run(application -> assertThat(application).hasFailed());
        context.withPropertyValues("execvori.native-api.endpoint=http://model.example.invalid/v1/chat/completions",
                "execvori.native-api.allow-loopback-http=true")
                .run(application -> assertThat(application).hasFailed());
        context.withPropertyValues("execvori.native-api.endpoint=http://127.0.0.1:18472/v1/chat/completions")
                .run(application -> assertThat(application).hasFailed());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(NativeProperties.class)
    static class Binding {}
}
