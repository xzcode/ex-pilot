package io.execvori.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class RunTest {
    private final Instant now = Instant.parse("2026-11-30T00:00:00Z");

    @Test
    void transitionReturnsNewSnapshotAndPreservesIdentity() {
        Run queued = Run.queued(UUID.randomUUID(), UUID.randomUUID(), now);
        Run running = queued.transitionTo(RunState.RUNNING, now.plusSeconds(1));
        Run complete = running.transitionTo(RunState.SUCCEEDED, now.plusSeconds(2));
        assertEquals(RunState.QUEUED, queued.state());
        assertEquals(queued.id(), complete.id());
        assertEquals(queued.sessionId(), complete.sessionId());
        assertEquals(now, complete.createdAt());
        assertEquals(now.plusSeconds(2), complete.updatedAt());
    }

    @ParameterizedTest
    @EnumSource(value = RunState.class, names = {"SUCCEEDED", "FAILED", "CANCELED"})
    void terminalAttemptsCannotReopen(RunState terminal) {
        Run run = new Run(UUID.randomUUID(), UUID.randomUUID(), terminal, now, now);
        for (RunState target : RunState.values()) {
            assertFalse(terminal.canTransitionTo(target));
            assertThrows(IllegalStateException.class, () -> run.transitionTo(target, now));
        }
    }

    @Test
    void queuedRunCannotSkipExecutionOrMoveTimeBackwards() {
        Run queued = Run.queued(UUID.randomUUID(), UUID.randomUUID(), now);
        assertThrows(IllegalStateException.class, () -> queued.transitionTo(RunState.SUCCEEDED, now));
        assertThrows(IllegalArgumentException.class, () -> queued.transitionTo(RunState.RUNNING, now.minusSeconds(1)));
        assertThrows(IllegalArgumentException.class,
                () -> new Run(queued.id(), queued.sessionId(), RunState.RUNNING, now, now.minusSeconds(1)));
    }

    @Test
    void approvalsAndRecoveryMustReturnToRunningBeforeSuccess() {
        Run running = Run.queued(UUID.randomUUID(), UUID.randomUUID(), now).transitionTo(RunState.RUNNING, now);
        Run waiting = running.transitionTo(RunState.WAITING_APPROVAL, now);
        assertThrows(IllegalStateException.class, () -> waiting.transitionTo(RunState.SUCCEEDED, now));
        Run recovering = waiting.transitionTo(RunState.PAUSED, now).transitionTo(RunState.RECOVERING, now);
        assertThrows(IllegalStateException.class, () -> recovering.transitionTo(RunState.SUCCEEDED, now));
        assertEquals(RunState.SUCCEEDED,
                recovering.transitionTo(RunState.RUNNING, now).transitionTo(RunState.SUCCEEDED, now).state());
    }
}
