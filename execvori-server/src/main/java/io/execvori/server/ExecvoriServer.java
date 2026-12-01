package io.execvori.server;

import io.execvori.control.DemoService;
import io.execvori.control.ExecutionService;
import io.execvori.control.WorkflowEvidenceService;
import io.execvori.control.store.ExecutionStore;
import io.execvori.runtime.codex.CodexRuntime;
import io.execvori.runtime.external.ClaudeCodeRuntime;
import io.execvori.runtime.external.OpenCodeRuntime;
import io.execvori.runtime.nativeapi.NativeRuntime;
import io.execvori.runtime.stub.StubRuntime;
import io.execvori.storage.SqliteExecutionStore;
import java.nio.file.Path;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/** Local durable control API with optional, explicitly enabled execution adapters. */
@SpringBootApplication
@EnableConfigurationProperties({CodexProperties.class, ExternalRuntimeProperties.class, NativeProperties.class})
public class ExecvoriServer {
    public static void main(String[] args) {
        SpringApplication.run(ExecvoriServer.class, args);
    }

    @Bean
    DemoService demoService() {
        return new DemoService();
    }

    @Bean(destroyMethod = "close")
    ExecutionStore executionStore(@Value("${execvori.database.path}") String databasePath) {
        return new SqliteExecutionStore(Path.of(databasePath));
    }

    // Spring destroys dependent beans first: executions stop before the store is closed.
    @Bean(destroyMethod = "close")
    ExecutionService executionService(ExecutionStore store,
            @Value("${execvori.execution.max-concurrency:4}") int maxConcurrency, CodexProperties codex,
            ExternalRuntimeProperties providers, NativeProperties nativeApi) {
        if (maxConcurrency < 1 || maxConcurrency > 256) {
            throw new IllegalArgumentException("execvori.execution.max-concurrency must be between 1 and 256");
        }
        return new ExecutionService(store, maxConcurrency,
                List.of(new StubRuntime(), new CodexRuntime(codex.options()),
                        new ClaudeCodeRuntime(providers.claude().options("claude")),
                        new OpenCodeRuntime(providers.opencode().options("opencode")),
                        new NativeRuntime(nativeApi.options())));
    }

    @Bean
    WorkflowEvidenceService workflowEvidenceService(ExecutionService executions, ExecutionStore store) {
        return new WorkflowEvidenceService(executions, store);
    }
}
