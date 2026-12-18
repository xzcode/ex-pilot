package io.execvori.server;

import io.execvori.control.DemoService;
import io.execvori.control.ExecutionService;
import io.execvori.control.WorkflowEvidenceService;
import io.execvori.control.engineering.EngineeringCatalog;
import io.execvori.control.engineering.EngineeringRuntime;
import io.execvori.control.engineering.EngineeringService;
import io.execvori.control.engineering.EngineeringStore;
import io.execvori.control.access.RemoteAccessService;
import io.execvori.control.teams.TeamService;
import io.execvori.control.remote.RemoteCoordinator;
import io.execvori.control.remote.RemoteRuntime;
import io.execvori.control.remote.RemoteWorkerStore;
import io.execvori.control.store.ExecutionStore;
import io.execvori.runtime.codex.CodexRuntime;
import io.execvori.runtime.external.ClaudeCodeRuntime;
import io.execvori.runtime.external.OpenCodeRuntime;
import io.execvori.runtime.nativeapi.NativeRuntime;
import io.execvori.runtime.exagent.ExAgentRuntime;
import io.execvori.runtime.stub.StubRuntime;
import io.execvori.storage.SqliteExecutionStore;
import io.execvori.server.worker.RemoteWorkerMain;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/** Local durable control API with optional, explicitly enabled execution adapters. */
@SpringBootApplication
@EnableConfigurationProperties({CodexProperties.class, ExternalRuntimeProperties.class, NativeProperties.class, ExAgentProperties.class, RemoteWorkerProperties.class, RemoteAccessProperties.class, EngineeringProperties.class})
public class ExecvoriServer {
    public static void main(String[] args) {
        if (args.length == 2 && "document-extract-worker".equals(args[0])) {
            DocumentExtractionWorker.main(new String[]{args[1]});
            return;
        }
        if (args.length > 0 && "worker".equals(args[0])) {
            RemoteWorkerMain.main(Arrays.copyOfRange(args, 1, args.length));
            return;
        }
        RemoteWorkerGateway.configureHttpLimits();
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

    @Bean(destroyMethod = "close")
    WorkbenchService workbenchService(ExecutionStore store, @Value("${execvori.database.path}") String databasePath) {
        // The database lease is acquired first. Each database owns a separate encrypted settings directory.
        Path database = Path.of(databasePath).toAbsolutePath().normalize();
        return new WorkbenchService(database.resolveSibling(database.getFileName() + ".workbench"));
    }

    @Bean
    RemoteCoordinator remoteCoordinator(ExecutionStore store, RemoteWorkerProperties properties) {
        return new RemoteCoordinator((RemoteWorkerStore) store, store, Duration.ofSeconds(properties.leaseSeconds()));
    }

    @Bean
    EngineeringCatalog engineeringCatalog(EngineeringProperties properties) {
        return properties.catalog();
    }

    @Bean
    EngineeringService engineeringService(ExecutionStore store, ExecutionService executions, EngineeringCatalog catalog) {
        return new EngineeringService(store, executions, catalog);
    }

    @Bean(destroyMethod = "close")
    RemoteWorkerGateway remoteWorkerGateway(RemoteCoordinator coordinator, RemoteWorkerProperties properties,
                                            ExecutionService executions) {
        // Local recovery and ownership must be ready before remote transport accepts a request.
        return new RemoteWorkerGateway(coordinator, properties);
    }

    @Bean
    RemoteAccessService remoteAccessService(ExecutionStore store, ExecutionService executions) {
        return new RemoteAccessService(store, executions);
    }

    @Bean
    TeamService teamService(ExecutionStore store) { return new TeamService(store); }

    @Bean(destroyMethod = "close")
    RemoteAccessGateway remoteAccessGateway(RemoteAccessService access, RemoteAccessProperties properties) {
        // The authenticated human listener closes before its shared execution service and database.
        return new RemoteAccessGateway(access, properties);
    }

    // Spring destroys dependent beans first: executions stop before the store is closed.
    @Bean(destroyMethod = "close")
    ExecutionService executionService(ExecutionStore store,
            @Value("${execvori.execution.max-concurrency:4}") int maxConcurrency, CodexProperties codex,
            ExternalRuntimeProperties providers, NativeProperties nativeApi, ExAgentProperties exAgent,
            RemoteCoordinator remote, RemoteWorkerProperties remoteProperties, EngineeringCatalog engineering,
            WorkbenchService workbench) {
        if (maxConcurrency < 1 || maxConcurrency > 256) {
            throw new IllegalArgumentException("execvori.execution.max-concurrency must be between 1 and 256");
        }
        List<io.execvori.runtime.spi.AgentRuntime> runtimes = new ArrayList<>(
                List.of(new StubRuntime(), new CodexRuntime(codex.options()),
                        new ClaudeCodeRuntime(providers.claude().options("claude")),
                        new OpenCodeRuntime(providers.opencode().options("opencode")),
                        new NativeRuntime(nativeApi.options()), new ExAgentRuntime(exAgent.options())));
        runtimes.add(new RemoteRuntime(remote, remoteProperties.enabled()));
        runtimes.add(new EngineeringRuntime(engineering, (EngineeringStore) store));
        runtimes.addAll(workbench.runtimes());
        ExecutionService executions = new ExecutionService(store, maxConcurrency, runtimes, List.of(workbench.directory()));
        workbench.attach(executions);
        return executions;
    }

    @Bean
    WorkflowEvidenceService workflowEvidenceService(ExecutionService executions, ExecutionStore store) {
        return new WorkflowEvidenceService(executions, store);
    }
}
