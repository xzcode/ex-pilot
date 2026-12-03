package io.execvori.server;

import io.execvori.control.ExecutionService;
import io.execvori.control.WorkflowIntegrationService;
import io.execvori.control.store.ExecutionStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class WorkflowIntegrationConfiguration {
    @Bean
    WorkflowIntegrationService workflowIntegrationService(ExecutionService executions, ExecutionStore store) {
        return new WorkflowIntegrationService(executions, store);
    }
}
