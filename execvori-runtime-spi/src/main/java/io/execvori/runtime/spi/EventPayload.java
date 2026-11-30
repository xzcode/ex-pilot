package io.execvori.runtime.spi;

import io.execvori.domain.RunState;
import java.util.Objects;

/** Version 1 payloads are typed and contain no provider credentials. */
public sealed interface EventPayload {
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
