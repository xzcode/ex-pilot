package io.execvori.server;

import io.execvori.runtime.exagent.ExAgentOptions;
import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Host-only service binding; the browser and task bodies cannot set destinations or credentials. */
@ConfigurationProperties(prefix = "execvori.ex-agent")
public record ExAgentProperties(@DefaultValue("false") boolean enabled,
                                @DefaultValue("http://127.0.0.1:7871/") URI endpoint,
                                @DefaultValue("EX_AGENT_SERVICE_TOKEN") String tokenEnvironment,
                                @DefaultValue("mock") String connection,
                                @DefaultValue("coding") String profile,
                                @DefaultValue("30") long requestTimeoutSeconds,
                                @DefaultValue("600") long runTimeoutSeconds,
                                @DefaultValue("2097152") int maxResponseBytes,
                                @DefaultValue("65536") int maxOutputChars) {
    public ExAgentProperties {
        new ExAgentOptions(enabled, endpoint, tokenEnvironment, connection, profile,
                Duration.ofSeconds(requestTimeoutSeconds), Duration.ofSeconds(runTimeoutSeconds),
                maxResponseBytes, maxOutputChars);
    }
    ExAgentOptions options() {
        return new ExAgentOptions(enabled, endpoint, tokenEnvironment, connection, profile,
                Duration.ofSeconds(requestTimeoutSeconds), Duration.ofSeconds(runTimeoutSeconds),
                maxResponseBytes, maxOutputChars);
    }
}
