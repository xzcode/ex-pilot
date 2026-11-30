package io.execvori.runtime.spi;

import io.execvori.domain.RunState;
import io.execvori.domain.ApprovalStatus;
import java.util.Objects;
import java.util.UUID;

/** Version 1 payloads are typed and contain no provider credentials. */
public sealed interface EventPayload {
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
