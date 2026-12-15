package io.execvori.runtime.codex;

import static org.junit.jupiter.api.Assertions.*;
import io.execvori.domain.Project;
import io.execvori.domain.Run;
import io.execvori.domain.RunState;
import io.execvori.runtime.spi.CancellationSource;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RunRequest;
import io.execvori.runtime.spi.RuntimeEvent;
import io.execvori.runtime.spi.SessionRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class CodexRuntimeTest {
    @TempDir Path temporary;

    @Test
    void finderPathRestoresOnlyTheExplicitStandardCodexInstallation() {
        assertEquals("/usr/bin:/bin:/opt/homebrew/bin",
                CodexRuntime.macCliPath("/opt/homebrew/bin/codex", "/usr/bin:/bin", "Mac OS X"));
        assertEquals("/usr/local/bin:/usr/bin", CodexRuntime.macCliPath("/usr/local/bin/codex",
                "/usr/local/bin:/usr/bin", "Mac OS X"));
        assertEquals("/usr/bin:/bin:/usr/sbin:/sbin:/opt/homebrew/bin",
                CodexRuntime.macCliPath("/opt/homebrew/bin/codex", null, "Mac OS X"));
        assertEquals("/usr/bin", CodexRuntime.macCliPath("/tmp/project/codex", "/usr/bin", "Mac OS X"));
        assertEquals("/usr/bin", CodexRuntime.macCliPath("/opt/homebrew/bin/codex", "/usr/bin", "Linux"));
        assertNull(CodexRuntime.macCliPath("codex", null, "Mac OS X"));
    }

    @Test
    void disabledAdapterNeverLaunchesAnExecutableOrNeedsACredential() {
        try (CodexRuntime runtime = new CodexRuntime(new CodexOptions(false, "missing-codex", null,
                Duration.ofSeconds(2), Duration.ofSeconds(2), 1024))) {
            assertFalse(runtime.availability().available());
            assertThrows(IllegalStateException.class, () -> runtime.openSession(new SessionRequest(project(temporary))));
        }
    }

    @Test
    void successHasTypedProvenanceStableOrderingAndDeadProcessBeforeTerminal() throws Exception {
        Path workspace = repository("success");
        List<RuntimeEvent> events = new ArrayList<>();
        AtomicLong pid = new AtomicLong();
        try (CodexRuntime runtime = runtime("success", workspace, 100000); var session = runtime.openSession(new SessionRequest(project(workspace)))) {
            var availability = runtime.availability();
            assertTrue(availability.available());
            assertTrue(availability.message().contains("not verified"));
            Run run = session.execute(request(), event -> {
                if (event.payload() instanceof EventPayload.RuntimeStarted started) pid.set(started.processId());
                if (event.type() == EventType.RUN_FINISHED) assertDead(pid.get());
                events.add(event);
            }, CancellationToken.NONE);
            assertEquals(RunState.SUCCEEDED, run.state());
            assertEquals("fixture result\n", Files.readString(workspace.resolve("result.txt")));
            for (int i = 0; i < events.size(); i++) {
                assertEquals(i + 1, events.get(i).sequence()); assertEquals(run.id(), events.get(i).runId());
                assertEquals("codex", events.get(i).source());
            }
            assertEquals(events.size(), events.stream().map(RuntimeEvent::eventId).distinct().count());
            assertTrue(events.stream().anyMatch(e -> e.payload() instanceof EventPayload.ToolUpdated t && Integer.valueOf(0).equals(t.exitCode())));
            assertTrue(events.stream().anyMatch(e -> e.payload() instanceof EventPayload.Artifact a && a.provenance().contains("test-turn") && a.content().contains("fixture result")));
            assertFalse(events.toString().contains("PRIVATE_TEST_CONFIG_VALUE"));
        }
    }

    @Test
    void providerFailureExitAndWrongProvenanceNeverBecomeSuccess() throws Exception {
        for (String mode : List.of("failed", "exit", "bad-thread", "unknown-item", "unknown-request", "malformed", "oversized")) {
            Path workspace = repository(mode);
            try (CodexRuntime runtime = runtime(mode, workspace, 100000); var session = runtime.openSession(new SessionRequest(project(workspace)))) {
                List<RuntimeEvent> events = new ArrayList<>();
                assertEquals(RunState.FAILED, session.execute(request(), events::add, CancellationToken.NONE).state(), mode);
                assertFalse(events.stream().anyMatch(e -> e.payload() instanceof EventPayload.RunFinished f && f.state() == RunState.SUCCEEDED), mode);
                assertDead(providerPid(workspace));
            }
        }
    }

    @Test
    void unsafeEffectiveSandboxOrMcpCannotStartATurn() throws Exception {
        for (String mode : List.of("sandbox-escape", "unsafe-mcp")) {
            Path workspace = repository(mode);
            try (CodexRuntime runtime = runtime(mode, workspace, 100000); var session = runtime.openSession(new SessionRequest(project(workspace)))) {
                assertEquals(RunState.FAILED, session.execute(request(), e -> { }, CancellationToken.NONE).state());
                assertFalse(Files.exists(workspace.resolve("turn-started")));
                assertFalse(Files.exists(workspace.resolve("result.txt")));
                assertDead(providerPid(workspace));
            }
        }
    }

    @Test
    void fileApprovalPreservesTypedIdAndShowsCompletePatchButDefaultCallerDeclines() throws Exception {
        Path approved = repository("approved");
        AtomicInteger calls = new AtomicInteger();
        try (CodexRuntime runtime = runtime("approval", approved, 100000); var session = runtime.openSession(new SessionRequest(project(approved)))) {
            Run run = session.execute(request(), e -> { }, CancellationToken.NONE, (approval, token) -> {
                calls.incrementAndGet();
                assertEquals("\"53\"", approval.providerRequestId());
                assertEquals("file-change", approval.operation());
                assertTrue(approval.description().contains("+fixture result"));
                assertTrue(approval.description().contains(approved.toString()));
                return true;
            });
            assertEquals(RunState.SUCCEEDED, run.state()); assertEquals(1, calls.get());
            assertTrue(Files.exists(approved.resolve("result.txt")));
        }
        Path denied = repository("denied");
        try (CodexRuntime runtime = runtime("approval", denied, 100000); var session = runtime.openSession(new SessionRequest(project(denied)))) {
            assertEquals(RunState.FAILED, session.execute(request(), e -> { }, CancellationToken.NONE).state());
            assertFalse(Files.exists(denied.resolve("result.txt")));
        }
    }

    @Test
    void commandEscalationAndOutsideFileRequestsAreDeclinedWithoutAnApprovalCallback() throws Exception {
        for (String mode : List.of("command-approval", "outside-approval")) {
            Path workspace = repository(mode);
            AtomicBoolean asked = new AtomicBoolean();
            try (CodexRuntime runtime = runtime(mode, workspace, 100000); var session = runtime.openSession(new SessionRequest(project(workspace)))) {
                assertEquals(RunState.FAILED, session.execute(request(), e -> { }, CancellationToken.NONE,
                        (approval, token) -> { asked.set(true); return true; }).state());
                assertFalse(asked.get()); assertFalse(Files.exists(workspace.resolve("result.txt")));
                if (mode.equals("command-approval")) assertEquals("true", Files.readString(workspace.resolve("command-denied")));
            }
        }
    }

    @Test
    void cancellationKillsOwnedDescendantBeforePublishingCanceled() throws Exception {
        Path workspace = repository("cancel");
        CancellationSource cancellation = new CancellationSource();
        CountDownLatch waiting = new CountDownLatch(1);
        AtomicLong pid = new AtomicLong();
        try (CodexRuntime runtime = runtime("descendant", workspace, 100000); var session = runtime.openSession(new SessionRequest(project(workspace)))) {
            CompletableFuture<Run> result = CompletableFuture.supplyAsync(() -> session.execute(request(), event -> {
                if (event.payload() instanceof EventPayload.RuntimeStarted started) pid.set(started.processId());
                if (event.payload() instanceof EventPayload.TextDelta) waiting.countDown();
                if (event.type() == EventType.RUN_FINISHED) {
                    assertDead(pid.get());
                    try { assertDead(Long.parseLong(Files.readString(workspace.resolve("descendant.pid")))); }
                    catch (java.io.IOException failure) { throw new AssertionError(failure); }
                }
            }, cancellation));
            try {
                assertTrue(waiting.await(5, TimeUnit.SECONDS));
                awaitFile(workspace.resolve("descendant.pid"));
                // Let the execution loop observe the descendant while its parent is still alive.
                Thread.sleep(100);
                cancellation.cancel();
                assertEquals(RunState.CANCELED, result.get(8, TimeUnit.SECONDS).state());
            } finally { cancellation.cancel(); session.close(); }
        }
    }

    @Test
    void interruptedRuntimeCloseIsBoundedAndPreservesTheCallingInterrupt() throws Exception {
        Path workspace = repository("close");
        CountDownLatch running = new CountDownLatch(1);
        try (CodexRuntime runtime = runtime("wait", workspace, 100000); var session = runtime.openSession(new SessionRequest(project(workspace)))) {
            CompletableFuture<Run> result = CompletableFuture.supplyAsync(() -> session.execute(request(), e -> {
                if (e.payload() instanceof EventPayload.TextDelta) running.countDown();
            }, CancellationToken.NONE));
            assertTrue(running.await(5, TimeUnit.SECONDS));
            Thread.currentThread().interrupt();
            try {
                long before = System.nanoTime(); runtime.close();
                assertTrue(Thread.currentThread().isInterrupted());
                assertTrue(System.nanoTime() - before < Duration.ofSeconds(4).toNanos());
            } finally { Thread.interrupted(); }
            assertEquals(RunState.CANCELED, result.get(5, TimeUnit.SECONDS).state());
            assertDead(providerPid(workspace));
            assertThrows(IllegalStateException.class, () -> session.execute(request(), e -> { }, CancellationToken.NONE));
        }
    }

    @Test
    void callbackFailurePropagatesAndProcessIsReapedWithoutATerminalSuccess() throws Exception {
        Path workspace = repository("observer");
        RuntimeException deliberate = new IllegalStateException("observer stopped");
        List<RuntimeEvent> events = new ArrayList<>();
        try (CodexRuntime runtime = runtime("success", workspace, 100000); var session = runtime.openSession(new SessionRequest(project(workspace)))) {
            RuntimeException actual = assertThrows(RuntimeException.class, () -> session.execute(request(), e -> {
                events.add(e);
                if (e.type() == EventType.RUNTIME_STARTED) throw deliberate;
            }, CancellationToken.NONE));
            assertSame(deliberate, actual);
            assertFalse(events.stream().anyMatch(e -> e.type() == EventType.RUN_FINISHED));
            assertDead(providerPid(workspace));
        }
    }

    @Test
    void pendingApprovalReceivesDeadlineCancellationAndCannotKeepTheProviderRunning() throws Exception {
        Path workspace = repository("approval-timeout");
        List<String> command = CodexProcessFixture.javaCommand("approval", workspace);
        AtomicBoolean expired = new AtomicBoolean();
        try (CodexRuntime runtime = new CodexRuntime(new CodexOptions(true, command.getFirst(), command.subList(1, command.size()), null,
                Duration.ofSeconds(5), Duration.ofSeconds(1), 100000)); var session = runtime.openSession(new SessionRequest(project(workspace)))) {
            Run run = session.execute(request(), e -> { }, CancellationToken.NONE, (approval, token) -> {
                while (!token.isCancellationRequested()) {
                    try { Thread.sleep(10); }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); break; }
                }
                expired.set(true);
                return false;
            });
            assertTrue(expired.get());
            assertEquals(RunState.FAILED, run.state());
            assertFalse(Files.exists(workspace.resolve("result.txt")));
            assertDead(providerPid(workspace));
        }
    }

    @Test
    void structuredImageInputReachesCodexAsExactInlineBytes() throws Exception {
        Path workspace = repository("image");
        var output = new java.io.ByteArrayOutputStream();
        var raster = new java.awt.image.BufferedImage(520, 520, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var random = new java.util.Random(42);
        for (int y = 0; y < raster.getHeight(); y++) for (int x = 0; x < raster.getWidth(); x++) raster.setRGB(x, y, random.nextInt(1 << 24));
        assertTrue(javax.imageio.ImageIO.write(raster, "png", output));
        byte[] bytes = output.toByteArray();
        assertTrue(bytes.length > 512 * 1024);
        assertTrue(bytes.length < io.execvori.runtime.spi.RunImage.MAX_TOTAL_BYTES);
        assertTrue(java.util.Base64.getEncoder().encode(bytes).length > 1024 * 1024);
        String sha = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        var image = new io.execvori.runtime.spi.RunImage(UUID.randomUUID(), "screenshot.png", "image/png", sha, bytes);
        List<RuntimeEvent> events = new ArrayList<>();
        try (CodexRuntime runtime = runtime("image-input", workspace, 100000); var session = runtime.openSession(new SessionRequest(project(workspace)))) {
            assertTrue(runtime.descriptor().capabilities().contains(io.execvori.runtime.spi.RuntimeCapability.IMAGE_INPUT));
            assertEquals(RunState.SUCCEEDED, session.executeWithImages(request(), List.of(image), events::add,
                    CancellationToken.NONE, (approval, token) -> false).state());
            assertEquals(sha, Files.readString(workspace.resolve("image-sha256")));
            assertFalse(events.toString().contains("data:image/"));
        }
    }

    @Test
    void toolOutputHonorsUtf8ByteCapAndAggregateRetentionBudget() throws Exception {
        Path workspace = repository("large");
        List<RuntimeEvent> events = new ArrayList<>();
        try (CodexRuntime runtime = runtime("large-output", workspace, 1024); var session = runtime.openSession(new SessionRequest(project(workspace)))) {
            assertEquals(RunState.SUCCEEDED, session.execute(request(), events::add, CancellationToken.NONE).state());
            var output = events.stream().map(RuntimeEvent::payload).filter(EventPayload.ToolUpdated.class::isInstance)
                    .map(EventPayload.ToolUpdated.class::cast).filter(t -> t.exitCode() != null).findFirst().orElseThrow();
            assertTrue(output.truncated());
            assertTrue(output.output().getBytes(StandardCharsets.UTF_8).length <= 65536);
            assertTrue(output.output().length() <= 1024);
            assertTrue(events.stream().anyMatch(e -> e.payload() instanceof EventPayload.RunFinished f && f.summary().contains("truncated")));
        }
    }

    private CodexRuntime runtime(String mode, Path workspace, int output) {
        List<String> command = CodexProcessFixture.javaCommand(mode, workspace);
        return new CodexRuntime(new CodexOptions(true, command.getFirst(), command.subList(1, command.size()), null,
                Duration.ofSeconds(5), Duration.ofSeconds(10), output));
    }
    private Path repository(String name) throws Exception {
        Path workspace = Files.createDirectory(temporary.resolve(name)).toRealPath();
        Process git = new ProcessBuilder("git", "init", "--quiet", workspace.toString()).redirectErrorStream(true).start();
        assertTrue(git.waitFor(5, TimeUnit.SECONDS)); assertEquals(0, git.exitValue());
        return workspace;
    }
    private static Project project(Path workspace) { return new Project(UUID.randomUUID(), "test", workspace, Instant.now()); }
    private static RunRequest request() { return new RunRequest(UUID.randomUUID(), "Run the deterministic process fixture"); }
    private static long providerPid(Path workspace) throws Exception { return Long.parseLong(Files.readString(workspace.resolve("provider.pid"))); }
    private static void assertDead(long pid) { assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false), "Owned process is still alive: " + pid); }
    private static void awaitFile(Path path) throws Exception {
        long end = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (!Files.exists(path) && System.nanoTime() < end) Thread.sleep(10);
        assertTrue(Files.exists(path));
    }
}
