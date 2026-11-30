package io.execvori.control;

import io.execvori.domain.Run;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.RuntimeEvent;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** An ephemeral demo result, not a durable session or restart checkpoint. */
public record DemoResult(String runtimeId, Run run, List<RuntimeEvent> events) {
    public DemoResult {
        if (runtimeId == null || runtimeId.isBlank()) {
            throw new IllegalArgumentException("Runtime id must not be blank");
        }
        Objects.requireNonNull(run, "run");
        events = List.copyOf(Objects.requireNonNull(events, "events"));
        if (!run.state().isTerminal() || events.isEmpty()) {
            throw new IllegalArgumentException("A demo result requires a completed run and its events");
        }
        HashSet<UUID> ids = new HashSet<>();
        for (int i = 0; i < events.size(); i++) {
            RuntimeEvent event = events.get(i);
            if (!event.runId().equals(run.id()) || event.sequence() != i + 1L || !ids.add(event.eventId())) {
                throw new IllegalArgumentException("Events must be unique and ordered for this run");
            }
        }
        if (!(events.getLast().payload() instanceof EventPayload.RunFinished finished)
                || finished.state() != run.state()) {
            throw new IllegalArgumentException("The final event must agree with the run's terminal state");
        }
    }
}
