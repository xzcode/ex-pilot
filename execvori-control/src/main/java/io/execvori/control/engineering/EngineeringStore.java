package io.execvori.control.engineering;

import static io.execvori.control.engineering.EngineeringProtocol.*;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.Session;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Shares the existing single-owner transaction boundary; execution inputs never mutate after insertion. */
public interface EngineeringStore {
    Optional<Execution> findIdempotentEngineeringExecution(UUID projectId, String key, String fingerprint);
    Execution createEngineeringExecution(Execution execution, Session session, ManagedRun run, String key, String fingerprint);
    Optional<Execution> findExecution(UUID id);
    Optional<Execution> findExecutionForRun(UUID runId);
    List<Execution> listEngineeringExecutions(UUID projectId, int limit, long offset);
    Evidence saveEngineeringEvidence(Evidence evidence);
    Optional<Evidence> findEngineeringEvidence(UUID executionId);
    Review reviewEngineeringExecution(UUID executionId, ReviewDecision decision, long expectedRevision,
                                      String evidenceSha256, String notes, Instant now);
    List<Review> listEngineeringReviews(UUID executionId, int limit, long offset);
    Optional<Milestone> findIdempotentEngineeringMilestone(UUID projectId, String key, String fingerprint);
    Milestone createEngineeringMilestone(Milestone milestone, String key, String fingerprint);
    Optional<Milestone> findEngineeringMilestone(UUID id);
    List<Milestone> listEngineeringMilestones(UUID projectId, int limit, long offset);
    MilestoneAcceptance acceptEngineeringMilestone(UUID milestoneId, UUID executionId, long expectedRevision, String notes, Instant now);
    List<MilestoneAcceptance> listEngineeringMilestoneHistory(UUID milestoneId, int limit, long offset);
    Reconciliation reconcileEngineeringExecution(UUID executionId, String notes, Instant now);
    List<Reconciliation> listEngineeringReconciliations(UUID executionId, int limit, long offset);
}
