package io.execvori.runtime.spi;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Sequence is positive and ordered per run; schema version is explicit. */
public record RuntimeEvent(UUID eventId, UUID runId, long sequence, Instant timestamp,
                           String source, int schemaVersion, EventType type, EventPayload payload) {
    public RuntimeEvent {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(timestamp, "timestamp");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(payload, "payload");
        if (sequence < 1 || schemaVersion < 1) {
            throw new IllegalArgumentException("Sequence and schema version must be positive");
        }
        if (source == null || source.isBlank()) {
            throw new IllegalArgumentException("Event source must not be blank");
        }
        EventType expected = switch (payload) {
            case EventPayload.StateChanged ignored -> EventType.STATE_CHANGED;
            case EventPayload.TextDelta ignored -> EventType.TEXT_DELTA;
            case EventPayload.RunFinished ignored -> EventType.RUN_FINISHED;
            case EventPayload.ApprovalRequested ignored -> EventType.APPROVAL_REQUESTED;
            case EventPayload.ApprovalResolved ignored -> EventType.APPROVAL_RESOLVED;
            case EventPayload.RuntimeStarted ignored -> EventType.RUNTIME_STARTED;
            case EventPayload.ToolUpdated ignored -> EventType.TOOL_UPDATED;
            case EventPayload.Artifact ignored -> EventType.ARTIFACT;
            case EventPayload.CancellationRequested ignored -> EventType.CANCELLATION_REQUESTED;
            case EventPayload.ModelUsage ignored -> EventType.MODEL_USAGE;
            case EventPayload.CheckpointSaved ignored -> EventType.CHECKPOINT_SAVED;
            case EventPayload.OperationStarted ignored -> EventType.OPERATION_STARTED;
            case EventPayload.RunResumed ignored -> EventType.RUN_RESUMED;
            case EventPayload.CheckpointPauseRequested ignored -> EventType.CHECKPOINT_PAUSE_REQUESTED;
        };
        if (type != expected) {
            throw new IllegalArgumentException("Event type and payload do not match");
        }
    }
}
