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
            };
        } catch (JsonProcessingException e) {
            throw new StoreException("Stored runtime event is invalid", e);
        }
    }
}
