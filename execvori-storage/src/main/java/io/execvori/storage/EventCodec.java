package io.execvori.storage;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.execvori.control.store.StoreException;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;

/** Only known payload classes are decoded; no polymorphic class names are accepted from the database. */
final class EventCodec {
    private final ObjectMapper mapper = new ObjectMapper();

    String encode(EventPayload payload) {
        try {
            return mapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new StoreException("Cannot encode runtime event", e);
        }
    }

    EventPayload decode(EventType type, String json) {
        try {
            return switch (type) {
                case STATE_CHANGED -> mapper.readValue(json, EventPayload.StateChanged.class);
                case TEXT_DELTA -> mapper.readValue(json, EventPayload.TextDelta.class);
                case RUN_FINISHED -> mapper.readValue(json, EventPayload.RunFinished.class);
                case APPROVAL_REQUESTED -> mapper.readValue(json, EventPayload.ApprovalRequested.class);
                case APPROVAL_RESOLVED -> mapper.readValue(json, EventPayload.ApprovalResolved.class);
                case RUNTIME_STARTED -> mapper.readValue(json, EventPayload.RuntimeStarted.class);
                case TOOL_UPDATED -> mapper.readValue(json, EventPayload.ToolUpdated.class);
                case ARTIFACT -> mapper.readValue(json, EventPayload.Artifact.class);
                case CANCELLATION_REQUESTED -> mapper.readValue(json, EventPayload.CancellationRequested.class);
                case MODEL_USAGE -> mapper.readValue(json, EventPayload.ModelUsage.class);
                case CHECKPOINT_SAVED -> mapper.readValue(json, EventPayload.CheckpointSaved.class);
                case OPERATION_STARTED -> mapper.readValue(json, EventPayload.OperationStarted.class);
                case RUN_RESUMED -> mapper.readValue(json, EventPayload.RunResumed.class);
                case CHECKPOINT_PAUSE_REQUESTED -> mapper.readValue(json, EventPayload.CheckpointPauseRequested.class);
            };
        } catch (JsonProcessingException e) {
            throw new StoreException("Stored runtime event is invalid", e);
        }
    }
}
