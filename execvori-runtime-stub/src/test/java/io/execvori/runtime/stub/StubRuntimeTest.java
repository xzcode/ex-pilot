package io.execvori.runtime.stub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import io.execvori.domain.Project;
import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.runtime.spi.CancellationSource;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RunRequest;
import io.execvori.runtime.spi.RuntimeEvent;
import io.execvori.runtime.spi.RuntimeSession;
import io.execvori.runtime.spi.SessionRequest;
import io.execvori.runtime.spi.UnsupportedCapabilityException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class StubRuntimeTest {
    private final Instant now = Instant.parse("2026-11-30T00:00:00Z");

    private SessionRequest sessionRequest() {
        return new SessionRequest(new Project(UUID.randomUUID(), "fixture", Path.of("").toAbsolutePath(), now));
    }

    private RunRequest runRequest() {
        return new RunRequest(UUID.randomUUID(), "Do not execute this; it is test input.");
    }

    @Test
    void streamsOrderedTypedEventsAndDeclaresItsFixtureBehavior() {
        List<RuntimeEvent> events = new ArrayList<>();
        try (StubRuntime runtime = new StubRuntime(Clock.fixed(now, ZoneOffset.UTC));
             RuntimeSession session = runtime.openSession(sessionRequest())) {
            Run run = session.execute(runRequest(), events::add, CancellationToken.NONE);
            assertEquals(RunState.SUCCEEDED, run.state());
            assertEquals(List.of(EventType.STATE_CHANGED, EventType.TEXT_DELTA, EventType.RUN_FINISHED),
                    events.stream().map(RuntimeEvent::type).toList());
            assertEquals(List.of(1L, 2L, 3L), events.stream().map(RuntimeEvent::sequence).toList());
            assertEquals(3, events.stream().map(RuntimeEvent::eventId).distinct().count());
            assertTrue(events.stream().allMatch(e -> e.runId().equals(run.id()) && e.timestamp().equals(now)
                    && e.schemaVersion() == 1 && e.source().equals("stub")));
            assertTrue(((EventPayload.TextDelta) events.get(1).payload()).text().contains("no model or tools"));
        }
    }

    @Test
    void preCanceledTokenPreventsTheRunningState() {
        List<RuntimeEvent> events = new ArrayList<>();
        CancellationSource cancellation = new CancellationSource();
        cancellation.cancel();
        try (StubRuntime runtime = new StubRuntime(); RuntimeSession session = runtime.openSession(sessionRequest())) {
            Run run = session.execute(runRequest(), events::add, cancellation);
            assertEquals(RunState.CANCELED, run.state());
            assertEquals(1, events.size());
            assertEquals(EventType.RUN_FINISHED, events.getFirst().type());
        }
    }

    @Test
    void cancelDuringStreamingTerminatesWithoutSuccess() {
        List<RuntimeEvent> events = new ArrayList<>();
        try (StubRuntime runtime = new StubRuntime(); RuntimeSession session = runtime.openSession(sessionRequest())) {
            Run run = session.execute(runRequest(), event -> {
                events.add(event);
                if (event.type() == EventType.STATE_CHANGED) {
                    session.cancel();
                }
            }, CancellationToken.NONE);
            assertEquals(RunState.CANCELED, run.state());
            assertEquals(List.of(EventType.STATE_CHANGED, EventType.RUN_FINISHED), events.stream().map(RuntimeEvent::type).toList());
            assertEquals(RunState.CANCELED, ((EventPayload.RunFinished) events.getLast().payload()).state());
            // Cancellation applies to one execution, not all future executions of the session.
            assertEquals(RunState.SUCCEEDED, session.execute(runRequest(), ignored -> {}, CancellationToken.NONE).state());
        }
    }

    @Test
    void closingRuntimeCancelsOwnedSessionsAndPreventsReuse() {
        try (StubRuntime runtime = new StubRuntime()) {
            RuntimeSession session = runtime.openSession(sessionRequest());
            Run run = session.execute(runRequest(), event -> {
                if (event.type() == EventType.STATE_CHANGED) {
                    runtime.close();
                }
            }, CancellationToken.NONE);
            assertEquals(RunState.CANCELED, run.state());
            assertThrows(IllegalStateException.class, () -> session.execute(runRequest(), ignored -> {}, CancellationToken.NONE));
            assertThrows(IllegalStateException.class, () -> runtime.openSession(sessionRequest()));
            session.close();
            runtime.close();
        }
    }

    @Test
    void observerFailurePropagatesWithoutReportingSuccessOrPoisoningTheSession() {
        List<RuntimeEvent> events = new ArrayList<>();
        RuntimeException failure = new RuntimeException("consumer failed");
        try (StubRuntime runtime = new StubRuntime(); RuntimeSession session = runtime.openSession(sessionRequest())) {
            RuntimeException actual = assertThrows(RuntimeException.class, () -> session.execute(runRequest(), event -> {
                events.add(event);
                throw failure;
            }, CancellationToken.NONE));
            assertSame(failure, actual);
            assertFalse(events.stream().anyMatch(e -> e.type() == EventType.RUN_FINISHED));
            assertEquals(RunState.SUCCEEDED, session.execute(runRequest(), ignored -> {}, CancellationToken.NONE).state());
        }
    }

    @Test
    @Timeout(10)
    void simultaneousRunOnSameSessionIsRejectedButIndependentSessionWorks() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (StubRuntime runtime = new StubRuntime();
             RuntimeSession session = runtime.openSession(sessionRequest());
             RuntimeSession other = runtime.openSession(sessionRequest());
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var running = executor.submit(() -> session.execute(runRequest(), event -> {
                if (event.type() == EventType.STATE_CHANGED) {
                    started.countDown();
                    try {
                        if (!release.await(5, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("Test synchronization timed out");
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(e);
                    }
                }
            }, CancellationToken.NONE));
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS));
                assertThrows(IllegalStateException.class, () -> session.execute(runRequest(), ignored -> {}, CancellationToken.NONE));
                assertEquals(RunState.SUCCEEDED, other.execute(runRequest(), ignored -> {}, CancellationToken.NONE).state());
                session.cancel();
            } finally {
                release.countDown();
            }
            assertEquals(RunState.CANCELED, running.get(5, TimeUnit.SECONDS).state());
        }
    }

    @Test
    void unsupportedResumeIsNotPretendedToWork() {
        try (StubRuntime runtime = new StubRuntime()) {
            assertThrows(UnsupportedCapabilityException.class, () -> runtime.resumeSession(sessionRequest(), "checkpoint"));
        }
    }
}
