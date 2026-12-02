package io.execvori.runtime.external;

import static org.junit.jupiter.api.Assertions.*;

import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.runtime.spi.CancellationSource;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RunRequest;
import io.execvori.runtime.spi.RuntimeCleanupException;
import io.execvori.runtime.spi.RuntimeEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class ExternalSessionTest {
    @TempDir Path temporary;

    @Test
    void successIsRecheckedAfterCleanupForCallerSessionCancellationInterruptAndDeadline() throws Exception {
        for (String signal : List.of("caller", "session", "interrupt", "deadline")) {
            CancellationSource cancellation = new CancellationSource();
            List<RuntimeEvent> events = new CopyOnWriteArrayList<>();
            Duration runTimeout = Duration.ofSeconds(signal.equals("deadline") ? 1 : 10);
            try (ExternalRuntime runtime = runtime(runTimeout);
                 CleanupSession session = new CleanupSession(runtime, temporary.toRealPath(), false);
                 var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                var result = executor.submit(() -> session.execute(new RunRequest(UUID.randomUUID(), "Synthetic terminal race"),
                        events::add, cancellation));
                try {
                    assertTrue(session.cleaned.await(10, TimeUnit.SECONDS), signal);
                    assertFalse(result.isDone(), "Terminal publication must wait for cleanup");
                    assertFalse(events.stream().anyMatch(event -> event.type() == EventType.RUN_FINISHED));
                    assertProviderStopped(events);
                    switch (signal) {
                        case "caller" -> cancellation.cancel();
                        case "session" -> session.cancel();
                        case "interrupt" -> session.executionThread.get().interrupt();
                        // start() sets a one-second deadline before the cleanup barrier is entered.
                        case "deadline" -> Thread.sleep(1100);
                        default -> fail("Unexpected fixture signal");
                    }
                    session.release.countDown();
                    RunState expected = signal.equals("deadline") ? RunState.FAILED : RunState.CANCELED;
                    assertEquals(expected, result.get(10, TimeUnit.SECONDS).state(), signal);
                    EventPayload.RunFinished terminal = assertInstanceOf(EventPayload.RunFinished.class, events.getLast().payload());
                    assertEquals(expected, terminal.state(), signal);
                    assertEquals(1, events.stream().filter(event -> event.type() == EventType.RUN_FINISHED).count());
                    if (signal.equals("deadline")) assertTrue(terminal.summary().contains("deadline"));
                } finally { session.release.countDown(); }
            }
        }
    }

    @Test
    void cleanupUncertaintyStillPreventsAnyTerminalResultDespiteLateCancellation() throws Exception {
        CancellationSource cancellation = new CancellationSource();
        List<RuntimeEvent> events = new CopyOnWriteArrayList<>();
        try (ExternalRuntime runtime = runtime(Duration.ofSeconds(10));
             CleanupSession session = new CleanupSession(runtime, temporary.toRealPath(), true);
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var result = executor.submit(() -> session.execute(new RunRequest(UUID.randomUUID(), "Synthetic cleanup uncertainty"),
                    events::add, cancellation));
            try {
                assertTrue(session.cleaned.await(10, TimeUnit.SECONDS));
                assertProviderStopped(events);
                cancellation.cancel(); session.release.countDown();
                ExecutionException failure = assertThrows(ExecutionException.class, () -> result.get(10, TimeUnit.SECONDS));
                assertInstanceOf(RuntimeCleanupException.class, failure.getCause());
                assertFalse(events.stream().anyMatch(event -> event.type() == EventType.RUN_FINISHED));
            } finally { session.release.countDown(); }
        }
    }

    private static void assertProviderStopped(List<RuntimeEvent> events) {
        EventPayload.RuntimeStarted started = events.stream().map(RuntimeEvent::payload)
                .filter(EventPayload.RuntimeStarted.class::isInstance).map(EventPayload.RuntimeStarted.class::cast)
                .findFirst().orElseThrow();
        assertFalse(ProcessHandle.of(started.processId()).map(ProcessHandle::isAlive).orElse(false));
    }

    private static ExternalRuntime runtime(Duration runTimeout) {
        String java = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
        ExternalOptions options = new ExternalOptions(true, java, List.of("-cp", System.getProperty("java.class.path"),
                CompletedProvider.class.getName()), null, Duration.ofSeconds(10), runTimeout, 4096);
        return new ExternalRuntime("fixture-cleanup", "Controlled cleanup fixture", options) {
            @Override String parseVersion(String output) { return "fixture"; }
            @Override ExternalSession newSession(Path workspace, Session metadata) { throw new UnsupportedOperationException(); }
        };
    }

    private static final class CleanupSession extends ExternalSession {
        final CountDownLatch cleaned = new CountDownLatch(1), release = new CountDownLatch(1);
        final AtomicReference<Thread> executionThread = new AtomicReference<>();
        private final boolean uncertain;

        CleanupSession(ExternalRuntime runtime, Path workspace, boolean uncertain) {
            super(runtime, workspace, new Session(UUID.randomUUID(), UUID.randomUUID(), runtime.id, Instant.now()));
            this.uncertain = uncertain;
        }

        @Override RunState perform(Execution execution) throws IOException, InterruptedException {
            executionThread.set(Thread.currentThread());
            execution.launch(owner.command(), Map.of());
            com.fasterxml.jackson.databind.JsonNode response;
            do { response = execution.receive(); } while (response == null);
            if (!response.path("result").asText().equals("complete")) throw new ProviderException("Unexpected fixture result");
            execution.start("fixture-task");
            return RunState.SUCCEEDED;
        }

        @Override void afterStop() {
            cleaned.countDown();
            boolean interrupted = false;
            try {
                while (true) {
                    try {
                        if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("Cleanup fixture was not released");
                        break;
                    } catch (InterruptedException signal) { interrupted = true; }
                }
                if (uncertain) throw new RuntimeCleanupException("Synthetic cleanup evidence is unavailable");
            } finally { if (interrupted) Thread.currentThread().interrupt(); }
        }
    }

    /** Actual owned child process: returns a matched synthetic result and waits for parent cleanup. */
    public static final class CompletedProvider {
        public static void main(String[] args) throws IOException {
            System.out.println("{\"result\":\"complete\"}"); System.out.flush();
            while (System.in.read() != -1) { }
        }
    }
}
