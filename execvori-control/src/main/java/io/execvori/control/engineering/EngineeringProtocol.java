package io.execvori.control.engineering;

import io.execvori.domain.RunState;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Immutable engineering plans and append-only human decisions. No record grants host authority. */
public final class EngineeringProtocol {
    public static final String RUNTIME_ID = "engineering";
    public static final int MAX_PLAN_BYTES = 256 * 1024;
    public static final int MAX_EVIDENCE_BYTES = 2 * 1024 * 1024;

    private EngineeringProtocol() { }

    public enum Kind { PIPELINE, GIT_COMMIT, GIT_PUSH, CI, DEPLOY }
    public enum ExecutionState { QUEUED, RUNNING, WAITING_APPROVAL, PAUSED, FAILED, CANCELED, REVIEW_REQUIRED, ACCEPTED, REJECTED }
    public enum ReviewDecision { ACCEPTED, REJECTED }
    public enum MilestoneState { OPEN, ACCEPTED, REVIEW_REQUIRED }

    /** The catalog owns the versioned, credential-free opaque plan encoding. */
    public record PlanSnapshot(String profileId, Kind kind, String workspace, String configurationSha256,
                               String sourceHead, String sourceSha256, String plan) {
        public PlanSnapshot {
            EngineeringProtocol.profileId(profileId);
            Objects.requireNonNull(kind, "kind");
            if (workspace == null || !Path.of(workspace).isAbsolute()) throw new IllegalArgumentException("An absolute engineering workspace is required");
            sha256(configurationSha256); sha256(sourceSha256);
            if (sourceHead == null || !sourceHead.matches("[a-f0-9]{40}|[a-f0-9]{64}")) throw new IllegalArgumentException("An exact source commit is required");
            bounded(plan, "plan", MAX_PLAN_BYTES);
        }
    }

    public record Execution(UUID id, UUID projectId, UUID sessionId, UUID runId, String profileId, String name,
                            Kind kind, UUID sourceExecutionId, UUID sourceReviewId, PlanSnapshot snapshot,
                            RunState runState, ExecutionState state, String evidenceSha256, String resultSourceSha256,
                            Review latestReview, Instant createdAt) {
        public Execution {
            Objects.requireNonNull(id); Objects.requireNonNull(projectId); Objects.requireNonNull(sessionId);
            Objects.requireNonNull(runId); Objects.requireNonNull(kind); Objects.requireNonNull(snapshot);
            Objects.requireNonNull(runState); Objects.requireNonNull(state); Objects.requireNonNull(createdAt);
            EngineeringProtocol.profileId(profileId); text(name, "name", 256);
            if (!profileId.equals(snapshot.profileId()) || kind != snapshot.kind()) throw new IllegalArgumentException("Engineering profile and immutable snapshot disagree");
            if ((sourceExecutionId == null) != (sourceReviewId == null)
                    || (kind == Kind.PIPELINE) != (sourceExecutionId == null)) {
                throw new IllegalArgumentException("An integration action requires one explicitly reviewed pipeline source");
            }
            if (evidenceSha256 != null) sha256(evidenceSha256);
            if (resultSourceSha256 != null) sha256(resultSourceSha256);
            if ((evidenceSha256 == null) != (resultSourceSha256 == null)) throw new IllegalArgumentException("Evidence source identity is required");
            if (latestReview != null && !latestReview.executionId().equals(id)) throw new IllegalArgumentException("Review belongs to another execution");
        }
    }

    public record Evidence(UUID executionId, String sha256, String sourceSha256, String content, Instant createdAt) {
        public Evidence {
            Objects.requireNonNull(executionId); Objects.requireNonNull(createdAt);
            EngineeringProtocol.sha256(sha256); EngineeringProtocol.sha256(sourceSha256);
            bounded(content, "evidence", MAX_EVIDENCE_BYTES);
        }
    }

    public record Review(UUID id, UUID executionId, long revision, ReviewDecision decision, String evidenceSha256,
                         String sourceSha256, String notes, Instant createdAt) {
        public Review {
            Objects.requireNonNull(id); Objects.requireNonNull(executionId); Objects.requireNonNull(decision); Objects.requireNonNull(createdAt);
            if (revision < 1) throw new IllegalArgumentException("Review revision must be positive");
            sha256(evidenceSha256); sha256(sourceSha256); text(notes, "review notes", 4096);
        }
    }

    public record Milestone(UUID id, UUID projectId, String name, String description, long revision,
                            MilestoneState state, UUID acceptedExecutionId, UUID acceptedReviewId,
                            Instant createdAt, Instant updatedAt) {
        public Milestone {
            Objects.requireNonNull(id); Objects.requireNonNull(projectId); Objects.requireNonNull(state);
            Objects.requireNonNull(createdAt); Objects.requireNonNull(updatedAt); text(name, "name", 256);
            if (description == null || description.length() > 4096 || revision < 0 || updatedAt.isBefore(createdAt)) throw new IllegalArgumentException("Invalid milestone metadata");
            if ((acceptedExecutionId == null) != (acceptedReviewId == null)
                    || (state == MilestoneState.OPEN) != (acceptedExecutionId == null)) throw new IllegalArgumentException("Accepted milestones require an exact execution and review");
        }
    }

    public record MilestoneAcceptance(UUID id, UUID milestoneId, long revision, UUID executionId, UUID reviewId,
                                      String evidenceSha256, String notes, Instant createdAt) {
        public MilestoneAcceptance {
            Objects.requireNonNull(id); Objects.requireNonNull(milestoneId); Objects.requireNonNull(executionId);
            Objects.requireNonNull(reviewId); Objects.requireNonNull(createdAt);
            if (revision < 1) throw new IllegalArgumentException("Milestone revision must be positive");
            sha256(evidenceSha256); text(notes, "acceptance notes", 4096);
        }
    }

    /** This records an operator's observed stop/target review; it never changes an uncertain operation. */
    public record Reconciliation(UUID id, UUID executionId, UUID runId, String notes, Instant createdAt) {
        public Reconciliation {
            Objects.requireNonNull(id); Objects.requireNonNull(executionId); Objects.requireNonNull(runId); Objects.requireNonNull(createdAt);
            text(notes, "reconciliation notes", 4096);
        }
    }

    public static ExecutionState state(RunState run, Review review) {
        return switch (run) {
            case QUEUED -> ExecutionState.QUEUED;
            case RUNNING, RECOVERING -> ExecutionState.RUNNING;
            case WAITING_APPROVAL -> ExecutionState.WAITING_APPROVAL;
            case PAUSED -> ExecutionState.PAUSED;
            case FAILED -> ExecutionState.FAILED;
            case CANCELED -> ExecutionState.CANCELED;
            case SUCCEEDED -> review == null ? ExecutionState.REVIEW_REQUIRED
                    : review.decision() == ReviewDecision.ACCEPTED ? ExecutionState.ACCEPTED : ExecutionState.REJECTED;
        };
    }

    public static void sha256(String value) {
        if (value == null || !value.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("An exact SHA-256 is required");
    }
    public static void profileId(String value) {
        if (value == null || !value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) throw new IllegalArgumentException("Invalid engineering profile id");
    }
    public static void text(String value, String field, int maximum) {
        if (value == null || value.isBlank() || value.length() > maximum) throw new IllegalArgumentException(field + " must contain 1.." + maximum + " characters");
    }
    private static void bounded(String value, String field, int maximum) {
        if (value == null || value.isBlank() || value.getBytes(StandardCharsets.UTF_8).length > maximum) throw new IllegalArgumentException(field + " exceeds its retained byte budget");
    }
}
