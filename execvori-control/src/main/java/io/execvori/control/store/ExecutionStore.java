package io.execvori.control.store;

import io.execvori.control.harness.HarnessMemory.*;
import io.execvori.domain.Approval;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.ManagedWorktree;
import io.execvori.domain.Project;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.domain.WorkspaceAuthorization;
import io.execvori.domain.WorkspaceExecutionGuard;
import io.execvori.domain.Workflow;
import io.execvori.domain.WorkflowNode;
import io.execvori.domain.WorkflowAttempt;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RuntimeEvent;
import io.execvori.runtime.spi.RuntimeCheckpoint;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.Set;

/** Durable transaction boundary. Returned events are committed before they become visible. */
public interface ExecutionStore extends AutoCloseable {
    Project createProject(Project project);
    Optional<Project> findProject(UUID id);
    List<Project> listProjects(int limit, long offset);
    Workflow createWorkflow(Workflow workflow, List<ManagedRun> runs, String idempotencyKey, String fingerprint);
    Workflow createWorkflow(Workflow workflow, List<ManagedRun> runs, String idempotencyKey, String fingerprint, WorkflowPlanSource source);
    Optional<WorkflowPlanSource> findWorkflowPlanSource(UUID workflowId);
    List<WorkflowAttempt> workflowAttempts(UUID workflowId, int limit, long offset);
    Optional<Workflow> findIdempotentWorkflowReplacement(UUID workflowId, String idempotencyKey, String fingerprint);
    Workflow replaceWorkflowNode(UUID workflowId, String nodeKey, UUID expectedRunId, WorkflowNode replacement,
                                 ManagedRun attempt, String reason, String idempotencyKey, String fingerprint);
    long unfinishedRuntimeCount(String runtimeId);
    void validateWorkflowCandidate(UUID sessionId);
    Optional<Workflow> findIdempotentWorkflow(UUID projectId, String idempotencyKey, String fingerprint);
    Optional<Workflow> findWorkflow(UUID id);
    List<Workflow> listWorkflows(UUID projectId, int limit, long offset);
    Optional<UUID> workflowForRun(UUID runId);
    boolean workflowOwnsSession(UUID sessionId);
    boolean hasActiveWorkflow(UUID projectId);
    boolean workflowOwnsProject(UUID workflowId, UUID projectId);
    Workflow requestWorkflowCancellation(UUID workflowId, Instant now);
    WorkflowEvidence saveWorkflowEvidence(UUID workflowId, String content, String sha256, Instant now);
    Optional<WorkflowEvidence> findWorkflowEvidence(UUID workflowId);
    List<WorkflowEvidence> listWorkflowEvidence(UUID workflowId, int limit, long offset);
    ManagedWorktree createManagedWorktree(ManagedWorktree worktree, Project project, Session session);
    Optional<ManagedWorktree> findManagedWorktree(UUID id);
    Optional<ManagedWorktree> findManagedWorktreeForProject(UUID projectId);
    List<ManagedWorktree> listManagedWorktrees(UUID parentProjectId, int limit, long offset);
    ManagedWorktree transitionManagedWorktree(UUID id, ManagedWorktree.State expected,
                                             ManagedWorktree.State next, String problem, Instant now);
    void recoverInterruptedWorktrees(Instant now);
    boolean hasUnfinishedRuns(UUID projectId);
    boolean hasUnfinishedRuntime(String runtimeId);
    /** Includes canonical-path aliases, retained guards and active workflow reservations. */
    boolean hasUnfinishedWorkspaceWork(String canonicalWorkspace);
    boolean hasUnfinishedWorkspaceWork(String canonicalWorkspace, UUID ignoredIntegrationId);
    /** Opaque stable directory identity; storage implementations can supply platform-specific metadata. */
    default Object workspaceDirectoryIdentity(java.nio.file.Path root) throws java.io.IOException {
        var attributes = java.nio.file.Files.readAttributes(root, java.nio.file.attribute.BasicFileAttributes.class,
                java.nio.file.LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isDirectory() || attributes.fileKey() == null)
            throw new java.io.IOException("Unverifiable directory identity");
        return List.of(attributes.fileKey(), attributes.creationTime());
    }
    Optional<WorkspaceAuthorization> findWorkspaceAuthorization(UUID projectId);
    WorkspaceAuthorization saveWorkspaceAuthorization(WorkspaceAuthorization authorization);
    Optional<WorkspaceExecutionGuard> findWorkspaceGuard(UUID projectId);
    WorkspaceExecutionGuard reconcileWorkspaceGuard(UUID projectId, UUID runId);
    Optional<RuntimeEvent> runtimeStartEvent(UUID runId);
    Session createSession(Session session);
    Optional<Session> findSession(UUID id);
    List<Session> listSessions(UUID projectId, int limit, long offset);
    MemoryCatalog projectMemories(UUID projectId, int limit, long offset);
    MemoryChange createProjectMemory(UUID projectId, long revision, String title, String content, Instant now);
    MemoryChange updateProjectMemory(UUID projectId, UUID memoryId, long revision, String title, String content, Instant now);
    MemoryChange deleteProjectMemory(UUID projectId, UUID memoryId, long revision, Instant now);
    ContextReview previewHarnessContext(UUID sessionId, String prompt, List<UUID> memoryIds);
    ContextReview reviewHarnessContext(UUID sessionId, String prompt, List<UUID> memoryIds, long expectedRevision);
    ManagedRun createHarnessRun(ManagedRun run, ContextReview context, IdempotencyRequest idempotency);
    Optional<ContextReceipt> findHarnessContext(UUID runId);
    ManagedRun createRun(ManagedRun run);
    ManagedRun createRun(ManagedRun run, IdempotencyRequest idempotency);
    ManagedRun createFollowUpRun(Session session, ManagedRun run, String contextSha256, String userPrompt, IdempotencyRequest idempotency);
    Optional<RunFollowUp> findFollowUp(UUID runId);
    Optional<ManagedRun> findIdempotentRun(IdempotencyRequest idempotency);
    ManagedRun createResumedRun(ManagedRun child, UUID sourceRunId, long expectedRevision,
                                String expectedSha256, IdempotencyRequest idempotency);
    Optional<RunCheckpoint> findCheckpoint(UUID runId);
    Optional<RunCheckpoint> findResumeCheckpoint(UUID childRunId);
    Optional<UUID> resumedRunId(UUID sourceRunId);
    Optional<RunOperation> pendingOperation(UUID runId);
    List<RunOperation> operations(UUID runId);
    void saveCheckpoint(UUID runId, RuntimeCheckpoint checkpoint, Instant now);
    void beginOperation(UUID runId, String operationId, String kind, String description, Instant now);
    void completeOperation(UUID runId, String operationId, RuntimeCheckpoint checkpoint, Instant now);
    ManagedRun requestCheckpointPause(UUID runId, Instant now);
    boolean isCheckpointPauseRequested(UUID runId);
    Optional<ManagedRun> findRun(UUID id);
    List<ManagedRun> listRuns(UUID sessionId, int limit, long offset);
    List<ManagedRun> queuedRuns(int limit);
    List<ManagedRun> queuedRuns(int limit, Set<UUID> blockedProjects);
    void claimRun(UUID runId, String canonicalWorkspace, Instant now);
    RuntimeEvent append(UUID runId, UUID eventId, String source, EventType type, EventPayload payload,
                        RunState expected, RunState next, Instant now);
    Approval requestApproval(UUID runId, UUID approvalId, String description, Instant now);
    Approval decideApproval(UUID approvalId, boolean approved, Instant now);
    void resumeAfterApproval(UUID runId, UUID approvalId, Instant now);
    Optional<Approval> findApproval(UUID id);
    List<Approval> listApprovals(UUID runId);
    ManagedRun cancelRun(UUID runId, Instant now);
    ManagedRun requestCancellation(UUID runId, Instant now);
    ManagedRun pauseRun(UUID runId, String reason, Instant now);
    List<ManagedRun> recoverInterrupted(Instant now);
    EventPage readEvents(UUID runId, long after, int limit);
    List<RuntimeEvent> artifactEvents(UUID runId);
    Optional<RuntimeEvent> artifactEvent(UUID runId, UUID eventId);
    @Override
    void close();
}
