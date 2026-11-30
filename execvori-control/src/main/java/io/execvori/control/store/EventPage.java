package io.execvori.control.store;

import io.execvori.runtime.spi.RuntimeEvent;
import java.util.List;
import java.util.Objects;

/** Atomic snapshot: lastSequence is the committed log tail, not necessarily the page tail. */
public record EventPage(List<RuntimeEvent> events, boolean terminal, long lastSequence) {
    public EventPage {
        events = List.copyOf(Objects.requireNonNull(events, "events"));
        if (lastSequence < 0) {
            throw new IllegalArgumentException("lastSequence must not be negative");
        }
    }
}
