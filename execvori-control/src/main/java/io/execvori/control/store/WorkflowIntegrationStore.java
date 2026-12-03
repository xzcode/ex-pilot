package io.execvori.control.store;

import io.execvori.control.WorkflowIntegration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Durable previews and reservations. An uncertain target mutation is never replayable. */
public interface WorkflowIntegrationStore {
    WorkflowIntegration saveWorkflowIntegration(WorkflowIntegration preview);
    Optional<WorkflowIntegration> findWorkflowIntegration(UUID id);
    List<WorkflowIntegration> listWorkflowIntegrations(UUID workflowId, int limit, long offset);
    WorkflowIntegration transitionWorkflowIntegration(UUID id, WorkflowIntegration.State expected,
                                                      WorkflowIntegration.State next, String problem, Instant now);
    void recoverInterruptedWorkflowIntegrations(Instant now);
    List<String> workflowIntegrationReservations();
}
