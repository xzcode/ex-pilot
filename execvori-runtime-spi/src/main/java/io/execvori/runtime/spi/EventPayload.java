package io.execvori.runtime.spi;

import io.execvori.domain.RunState;
import io.execvori.domain.ApprovalStatus;
import java.util.Objects;
import java.util.UUID;

/** Version 1 payloads are typed and contain no provider credentials. */
public sealed interface EventPayload {
    /** Contains metadata only; full model context is stored separately from the event stream. */
    record CheckpointSaved(long revision, String format, String sha256, String summary) implements EventPayload {
        public CheckpointSaved {
            if (revision < 1 || format == null || !format.matches("[A-Za-z0-9._-]{1,64}")
                    || sha256 == null || !sha256.matches("[a-f0-9]{64}")
                    || summary == null || summary.isBlank() || summary.length() > 2048) {
                throw new IllegalArgumentException("Invalid checkpoint event");
            }
        }
    }

    record OperationStarted(String operationId, String kind, String description) implements EventPayload {
        public OperationStarted {
            if (operationId == null || !operationId.matches("[A-Za-z0-9._:-]{1,192}")
                    || kind == null || !kind.matches("[a-z][a-z0-9_-]{0,31}")
                    || description == null || description.isBlank() || description.length() > 2048) {
                throw new IllegalArgumentException("Invalid operation intent event");
            }
        }
    }

    record RunResumed(UUID sourceRunId, long sourceRevision, String checkpointSha256) implements EventPayload {
        public RunResumed {
            Objects.requireNonNull(sourceRunId, "sourceRunId");
            if (sourceRevision < 1 || checkpointSha256 == null || !checkpointSha256.matches("[a-f0-9]{64}")) {
                throw new IllegalArgumentException("Invalid continuation event");
            }
        }
    }

    record CheckpointPauseRequested(String reason) implements EventPayload {
        public CheckpointPauseRequested { Objects.requireNonNull(reason, "reason"); }
    }

    /** Provider-reported accounting, not a price or a pre-request input-token estimate. */
    record ModelUsage(int turn, long promptTokens, long completionTokens, long totalTokens,
                      long cumulativeTokens) implements EventPayload {
        public ModelUsage {
            if (turn < 1 || promptTokens < 0 || completionTokens < 0 || totalTokens < 0
                    || promptTokens > Long.MAX_VALUE - completionTokens
                    || promptTokens + completionTokens != totalTokens || cumulativeTokens < totalTokens) {
                throw new IllegalArgumentException("Invalid model usage accounting");
            }
        }
    }

    record RuntimeStarted(String version, long processId, String threadId, String model) implements EventPayload {
        public RuntimeStarted {
            Objects.requireNonNull(version, "version");
            Objects.requireNonNull(threadId, "threadId");
            if (processId < 1 || threadId.isBlank()) throw new IllegalArgumentException("Invalid runtime identity");
        }
    }

    record ToolUpdated(String itemId, String tool, String status, String detail, String output,
                       Integer exitCode, boolean truncated) implements EventPayload {
        public ToolUpdated {
            Objects.requireNonNull(itemId, "itemId");
            Objects.requireNonNull(tool, "tool");
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(detail, "detail");
            Objects.requireNonNull(output, "output");
        }
    }

    record Artifact(String name, String mediaType, String content, boolean truncated,
                    String provenance) implements EventPayload {
        public Artifact {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(mediaType, "mediaType");
            Objects.requireNonNull(content, "content");
            Objects.requireNonNull(provenance, "provenance");
            if (name.isBlank() || mediaType.isBlank() || provenance.isBlank()) {
                throw new IllegalArgumentException("Artifact name, media type and provenance are required");
            }
        }
    }

    record CancellationRequested(String reason) implements EventPayload {
        public CancellationRequested { Objects.requireNonNull(reason, "reason"); }
    }

    record ApprovalRequested(UUID approvalId, String description) implements EventPayload {
        public ApprovalRequested {
            Objects.requireNonNull(approvalId, "approvalId");
            if (description == null || description.isBlank()) {
                throw new IllegalArgumentException("Approval description must not be blank");
            }
        }
    }

    record ApprovalResolved(UUID approvalId, ApprovalStatus status) implements EventPayload {
        public ApprovalResolved {
            Objects.requireNonNull(approvalId, "approvalId");
            Objects.requireNonNull(status, "status");
            if (status == ApprovalStatus.PENDING) {
                throw new IllegalArgumentException("An approval resolution cannot be pending");
            }
        }
    }

    record StateChanged(RunState previous, RunState current) implements EventPayload {
        public StateChanged {
            Objects.requireNonNull(previous, "previous");
            Objects.requireNonNull(current, "current");
            if (!previous.canTransitionTo(current)) {
                throw new IllegalArgumentException("Event must describe a valid state transition");
            }
        }
    }

    record TextDelta(String text) implements EventPayload {
        public TextDelta {
            Objects.requireNonNull(text, "text");
        }
    }

    record RunFinished(RunState state, String summary) implements EventPayload {
        public RunFinished {
            Objects.requireNonNull(state, "state");
            if (!state.isTerminal()) {
                throw new IllegalArgumentException("RunFinished requires a terminal state");
            }
            if (summary == null || summary.isBlank()) {
                throw new IllegalArgumentException("Completion summary must not be blank");
            }
        }
    }
}
