package io.execvori.server;

import io.execvori.control.DemoService;
import io.execvori.control.ExecutionService;
import io.execvori.control.store.ExecutionStore;
import io.execvori.storage.SqliteExecutionStore;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/** Local durable control API. The only runtime is the deterministic stub. */
@SpringBootApplication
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
            @Value("${execvori.execution.max-concurrency:4}") int maxConcurrency) {
        if (maxConcurrency < 1 || maxConcurrency > 256) {
            throw new IllegalArgumentException("execvori.execution.max-concurrency must be between 1 and 256");
        }
        return new ExecutionService(store, maxConcurrency);
    }
}
