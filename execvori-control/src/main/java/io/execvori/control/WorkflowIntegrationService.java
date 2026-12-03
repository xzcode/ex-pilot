package io.execvori.control;

import io.execvori.control.WorkflowIntegration.State;
import io.execvori.control.store.ExecutionStore;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreNotFoundException;
import io.execvori.control.store.WorkflowIntegrationStore;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Explicit reviewed integration, durable target ownership, and observation-only recovery. */
public final class WorkflowIntegrationService {
    private final ExecutionService executions;
    private final WorkflowIntegrationStore store;

    public WorkflowIntegrationService(ExecutionService executions, ExecutionStore store) {
        this.executions = Objects.requireNonNull(executions);
        if (!(store instanceof WorkflowIntegrationStore integrations)) throw new IllegalArgumentException("The store must support durable workflow integration");
        this.store = integrations;
    }

    public List<WorkflowIntegration> integrations(UUID workflowId, int limit, long offset) {
        executions.workflow(workflowId);
        return store.listWorkflowIntegrations(workflowId, limit, offset);
    }

    public WorkflowIntegration integration(UUID workflowId, UUID id) {
        WorkflowIntegration plan = store.findWorkflowIntegration(id).orElseThrow(() -> new StoreNotFoundException("Workflow integration not found"));
        if (!plan.workflowId().equals(workflowId)) throw new StoreNotFoundException("Workflow integration does not belong to this workflow");
        return plan;
    }

    public WorkflowIntegration preview(UUID workflowId, UUID targetProjectId) {
        WorkflowIntegration plan = executions.withWorkflowIntegration(workflowId, targetProjectId, null,
                workspaces -> WorkflowIntegrationGit.preview(workspaces.workflow(), workspaces.target()));
        return store.saveWorkflowIntegration(plan);
    }

    public WorkflowIntegration apply(UUID workflowId, UUID id, String reviewedSha256) {
        WorkflowIntegration plan = integration(workflowId, id);
        if (!plan.sha256().equals(reviewedSha256)) throw new StoreConflictException("Review the exact retained integration SHA-256 before applying");
        if (plan.state() == State.APPLIED) return plan;
        if (plan.state() != State.PREVIEWED) throw new StoreConflictException("This integration cannot be applied or replayed; inspect its retained state");
        boolean[] ownsIntent = { false };
        try {
            executions.withWorkflowIntegration(workflowId, plan.targetProjectId(), id, workspaces -> {
                WorkflowIntegration current = integration(workflowId, id);
                if (current.state() != State.PREVIEWED) throw new StoreConflictException("The integration state changed before application");
                WorkflowIntegrationGit.verifyInputs(workspaces.workflow(), current);
                // A lost database commit acknowledgement can leave APPLYING durable even when this call throws.
                ownsIntent[0] = true;
                store.transitionWorkflowIntegration(id, State.PREVIEWED, State.APPLYING, null, Instant.now());
                WorkflowIntegrationGit.apply(current);
                return true;
            });
            // Keep the reservation until the gate has also rechecked grants and ownership after the effect.
            return store.transitionWorkflowIntegration(id, State.APPLYING, State.APPLIED, null, Instant.now());
        } catch (RuntimeException failure) {
            WorkflowIntegration current = integration(workflowId, id);
            if (current.state() == State.APPLIED) return current;
            if (!ownsIntent[0] || current.state() != State.APPLYING) throw failure;
            String detail = failure.getMessage() == null ? "Target application did not complete with a verified receipt" : failure.getMessage();
            if (detail.length() > 4096) detail = detail.substring(0, 4096);
            return store.transitionWorkflowIntegration(id, State.APPLYING, State.RECOVERY_REQUIRED,
                    detail + ". The target remains reserved. Inspect the target and owned processes before explicit retirement; no automatic replay or reset is allowed.", Instant.now());
        }
    }

    public WorkflowIntegration reconcile(UUID workflowId, UUID id, boolean confirmedStopped,
                                         boolean confirmedTargetReviewed, String notes) {
        if (!confirmedStopped || !confirmedTargetReviewed) {
            throw new IllegalArgumentException("Confirm owned processes stopped and the actual target was reviewed before retiring an unresolved integration");
        }
        if (notes == null || notes.isBlank() || notes.length() > 4096) throw new IllegalArgumentException("Reconciliation notes must be nonblank text of at most 4096 characters");
        WorkflowIntegration plan = integration(workflowId, id);
        if (plan.state() == State.RETIRED) return plan;
        if (plan.state() != State.RECOVERY_REQUIRED) throw new StoreConflictException("Only an unresolved integration can be retired after manual review");
        String observation = executions.withWorkflowIntegrationReconciliation(plan.targetProjectId(), id, target -> {
            WorkflowIntegration current = integration(workflowId, id);
            if (current.state() != State.RECOVERY_REQUIRED) throw new StoreConflictException("The unresolved integration changed during reconciliation");
            return WorkflowIntegrationGit.observeTarget(current);
        });
        return store.transitionWorkflowIntegration(id, State.RECOVERY_REQUIRED, State.RETIRED,
                observation + " Operator review: " + notes, Instant.now());
    }
}
