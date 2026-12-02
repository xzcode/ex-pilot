package io.execvori.control.workbench;

import static org.junit.jupiter.api.Assertions.*;

import io.execvori.domain.ManagedRun;
import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RuntimeEvent;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class WorkbenchUsageTest {
    @Test
    void coverageRequiresMatchingObservedCallsAndReadTerminalEvidenceWhileDuplicateEventsAreNotBilledTwice() {
        Instant now = Instant.parse("2026-12-02T10:00:00Z");
        Session session = new Session(UUID.randomUUID(), UUID.randomUUID(), "workbench-usage", now);
        ManagedRun run = new ManagedRun(new Run(UUID.randomUUID(), session.id(), RunState.SUCCEEDED, now, now.plusSeconds(1)),
                "Usage fixture", "normal", null);
        var binding = new ProfileRuntime.Binding(session.runtimeId(), "Fixture", "native-api", "frozen-model",
                ProfileRuntime.Policy.ASK, "", BigDecimal.ONE, new BigDecimal("2"), "USD", "a".repeat(64));
        var observedCall = event(run, EventType.TOOL_UPDATED,
                new EventPayload.ToolUpdated("model-1", "model", "started", "fixture", "", null, false));
        var reported = event(run, EventType.MODEL_USAGE, new EventPayload.ModelUsage(1, 10, 5, 15, 1000));
        var finished = event(run, EventType.RUN_FINISHED, new EventPayload.RunFinished(RunState.SUCCEEDED, "Finished"));

        // A terminal row can become visible after an earlier event page was read. Its unseen tail is still unknown.
        var pageBeforeFinish = WorkbenchUsage.run(run, session, binding, List.of(observedCall, reported), null, now);
        assertEquals("partial", pageBeforeFinish.usageCoverage());
        assertEquals("partial", pageBeforeFinish.estimateCoverage());

        var events = new ArrayList<>(List.of(observedCall, reported, reported, finished));
        var complete = WorkbenchUsage.run(run, session, binding, events, null, now);
        assertEquals("complete", complete.usageCoverage());
        assertEquals(15, complete.totalTokens()); assertEquals(1, complete.reportedTurns());
        assertEquals("0.00002", complete.estimatedCost());

        events.add(event(run, EventType.MODEL_USAGE, new EventPayload.ModelUsage(2, 1, 1, 2, 1002)));
        var excessReports = WorkbenchUsage.run(run, session, binding, events, null, now);
        assertEquals("partial", excessReports.usageCoverage());
        assertEquals("partial", excessReports.estimateCoverage());
        assertEquals(17, excessReports.totalTokens());

        var noReport = WorkbenchUsage.run(run, session, binding, List.of(observedCall, finished), null, now);
        assertEquals("unknown", noReport.usageCoverage()); assertEquals("unknown", noReport.estimateCoverage());
        assertNull(noReport.estimatedCost()); assertEquals(1L, noReport.unreportedCalls());
    }

    private static RuntimeEvent event(ManagedRun run, EventType type, EventPayload payload) {
        return new RuntimeEvent(UUID.randomUUID(), run.run().id(), 1, run.run().createdAt(), "workbench-usage", 1, type, payload);
    }
}
