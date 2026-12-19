package io.execvori.storage;

import static org.junit.jupiter.api.Assertions.*;

import io.execvori.control.ExecutionService;
import io.execvori.control.store.ExecutionStore;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.RunState;
import io.execvori.runtime.spi.EventType;
import java.lang.management.ManagementFactory;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(20)
class WaitFixtureCancellationOrderingTest {
    @TempDir Path directory;

    @Test
    void delayedStartupTextCannotOvertakeAnAlreadyTimestampedCancellation() throws Exception {
        CountDownLatch startupRead = new CountDownLatch(1), releaseStartup = new CountDownLatch(1);
        CountDownLatch cancelEntered = new CountDownLatch(1), releaseCancel = new CountDownLatch(1);
        CountDownLatch textCommitted = new CountDownLatch(1);
        AtomicBoolean parked = new AtomicBoolean();
        AtomicReference<Thread> worker = new AtomicReference<>(), caller = new AtomicReference<>();
        AtomicReference<Instant> cancellationTime = new AtomicReference<>();
        try (var store = new SqliteExecutionStore(directory.resolve("ordering.db"))) {
            ExecutionStore coordinated = (ExecutionStore) Proxy.newProxyInstance(
                    ExecutionStore.class.getClassLoader(), new Class<?>[] {ExecutionStore.class},
                    (proxy, method, args) -> {
                        // Claim has committed RUNNING, but the wait scenario has not yet sampled
                        // its first text timestamp. No store monitor is held while this is parked.
                        if (method.getName().equals("findRun")
                                && Thread.currentThread().getName().startsWith("execvori-worker")
                                && parked.compareAndSet(false, true)) {
                            Object result;
                            try { result = method.invoke(store, args); }
                            catch (InvocationTargetException error) { throw error.getCause(); }
                            worker.set(Thread.currentThread());
                            startupRead.countDown();
                            assertTrue(releaseStartup.await(5, TimeUnit.SECONDS), "Startup read was not released");
                            return result;
                        }
                        if (method.getName().equals("cancelRun") && Thread.currentThread() == caller.get()) {
                            assertFalse(Thread.holdsLock(store), "Do not wait while holding the SQLite monitor");
                            cancellationTime.set((Instant) args[1]);
                            cancelEntered.countDown();
                            assertTrue(releaseCancel.await(5, TimeUnit.SECONDS), "Cancellation was not released");
                        }
                        try {
                            Object result = method.invoke(store, args);
                            if (method.getName().equals("append") && args[3] == EventType.TEXT_DELTA) {
                                textCommitted.countDown();
                            }
                            return result;
                        } catch (InvocationTargetException error) { throw error.getCause(); }
                    });
            try (var executions = new ExecutionService(coordinated, 1);
                 var callers = Executors.newSingleThreadExecutor()) {
                var project = executions.createProject("Cancellation ordering", directory.toString());
                var session = executions.createSession(project.id(), "stub");
                var run = executions.startRun(session.id(), "Cancel before the first text", "wait");
                try {
                    assertTrue(startupRead.await(5, TimeUnit.SECONDS), "Wait fixture did not reach its initial read");
                    var cancellation = callers.submit(() -> {
                        caller.set(Thread.currentThread());
                        return executions.cancel(run.run().id());
                    });
                    assertTrue(cancelEntered.await(5, TimeUnit.SECONDS), "Cancellation did not reach the store boundary");
                    // Avoid relying on wall-clock resolution: the worker's following timestamp
                    // must be newer than the cancellation timestamp already supplied to the store.
                    await(() -> Instant.now().isAfter(cancellationTime.get()));
                    releaseStartup.countDown();
                    // The old path commits text outside the dispatcher gate. The repaired path
                    // waits on the cancellation owner's monitor before touching SQLite. Release
                    // either observed ordering without sleeps that merely hope to hit the race.
                    await(() -> textCommitted.getCount() == 0 || blockedBy(worker.get(), caller.get()));
                    releaseCancel.countDown();
                    ManagedRun canceled = cancellation.get(5, TimeUnit.SECONDS);
                    assertEquals(RunState.CANCELED, canceled.run().state());
                    await(() -> !executions.executionActive(run.run().id()));
                    var events = store.readEvents(run.run().id(), 0, 100).events();
                    assertEquals(EventType.RUN_FINISHED, events.getLast().type());
                    assertEquals(1, events.stream().filter(event -> event.type() == EventType.RUN_FINISHED).count());
                    assertEquals(0, events.stream().filter(event -> event.type() == EventType.TEXT_DELTA).count(),
                            "The canceled wait fixture must not append its startup text after the terminal receipt");
                    for (int i = 1; i < events.size(); i++) {
                        assertEquals(events.get(i - 1).sequence() + 1, events.get(i).sequence());
                        assertFalse(events.get(i).timestamp().isBefore(events.get(i - 1).timestamp()));
                    }
                    assertEquals(RunState.CANCELED, store.findRun(run.run().id()).orElseThrow().run().state());
                } finally {
                    releaseStartup.countDown();
                    releaseCancel.countDown();
                }
            }
        }
    }

    private static boolean blockedBy(Thread worker, Thread caller) {
        if (worker == null || caller == null) return false;
        var info = ManagementFactory.getThreadMXBean().getThreadInfo(worker.threadId());
        return info != null && info.getThreadState() == Thread.State.BLOCKED
                && info.getLockOwnerId() == caller.threadId();
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= deadline) fail("Expected ordering was not observed");
            Thread.sleep(1);
        }
    }
}
