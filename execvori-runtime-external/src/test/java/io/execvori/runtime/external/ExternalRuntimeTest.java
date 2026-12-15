package io.execvori.runtime.external;

import io.execvori.domain.Project;
import io.execvori.domain.RunState;
import io.execvori.runtime.spi.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ExternalRuntimeTest {
    @TempDir Path temporary;
    private Project project() throws Exception {
        Path workspace = Files.createTempDirectory(temporary, "repo-").toRealPath();
        Process git = new ProcessBuilder("git", "init", "--quiet", workspace.toString()).start();
        assertTrue(git.waitFor(5, TimeUnit.SECONDS)); assertEquals(0, git.exitValue());
        return new Project(UUID.randomUUID(), "Fixture repository", workspace, Instant.now());
    }
    private ExternalRuntime runtime(String provider, String scenario) {
        String java = Path.of(System.getProperty("java.home"), "bin", System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
        Path fixtureHome;
        try { fixtureHome = Files.createDirectories(temporary.resolve("isolated-fixture-home")).toRealPath(); }
        catch (java.io.IOException failure) { throw new IllegalStateException("Cannot create the controlled fixture home", failure); }
        ExternalOptions options = new ExternalOptions(true, java, List.of("-cp", System.getProperty("java.class.path"),
                ProviderFixture.class.getName(), provider, scenario), null, Duration.ofSeconds(10), Duration.ofSeconds(10), 65536);
        return provider.equals("claude") ? new ClaudeCodeRuntime(options, Map.of(), fixtureHome) : new OpenCodeRuntime(options,
                Map.of("OPENCODE_DB", ":memory:"), fixtureHome);
    }
    private boolean supported(String provider) {
        return provider.equals("claude") ? ClaudeCodeRuntime.supportedFilesystem() : OpenCodeRuntime.supportedPlatform();
    }
    private void assertUnsupportedWithoutLaunching(RuntimeSession session) {
        List<RuntimeEvent> events = new ArrayList<>();
        var result = session.execute(new RunRequest(UUID.randomUUID(), "Unsupported host must fail closed"), events::add, CancellationToken.NONE,
                (request, token) -> fail("Unsupported platform must never request approval"));
        assertEquals(RunState.FAILED, result.state());
        assertFalse(events.stream().anyMatch(event -> event.type() == EventType.RUNTIME_STARTED));
        assertFalse(events.stream().anyMatch(event -> event.type() == EventType.TOOL_UPDATED));
    }
    @Test void actualCliVersionTextIsAcceptedOnlyForTheAuditedRelease() {
        try (ExternalRuntime opencode = runtime("opencode", "normal"); ExternalRuntime claude = runtime("claude", "normal")) {
            assertEquals("2.4.3", opencode.parseVersion("opencode v2.4.3\n"));
            assertEquals("2.4.3", opencode.parseVersion("2.4.3\n"));
            assertNull(opencode.parseVersion("opencode v2.4.4\n"));
            assertNull(opencode.parseVersion("1.19.6\n"));
            assertEquals("2.1.332", claude.parseVersion("2.1.332 (Claude Code)\n"));
            assertNull(claude.parseVersion("2.1.210 (Claude Code)\n"));
        }
    }

    @Test void bothProvidersExecuteOnlyAReviewedScopedChangeAndEmitDurableCompatibleEvents() throws Exception {
        for (String provider : List.of("claude", "opencode")) {
            Project project = project();
            try (ExternalRuntime runtime = runtime(provider, "normal"); RuntimeSession session = runtime.openSession(new SessionRequest(project))) {
                assertEquals(supported(provider), runtime.availability().available());
                if (!supported(provider)) { assertUnsupportedWithoutLaunching(session); continue; }
                List<RuntimeEvent> events = new ArrayList<>();
                int[] approved = {0};
                var run = session.execute(new RunRequest(UUID.randomUUID(), "Write a test file"), events::add, CancellationToken.NONE, (request, token) -> {
                    assertTrue(request.description().contains("verified")); assertEquals("fileChange", request.operation()); approved[0]++; return true;
                });
                assertEquals(RunState.SUCCEEDED, run.state()); assertEquals(1, approved[0]);
                assertEquals("verified\n", Files.readString(project.workspace().resolve("result.txt")));
                assertTrue(events.stream().anyMatch(event -> event.type() == EventType.RUNTIME_STARTED));
                assertTrue(events.stream().anyMatch(event -> event.type() == EventType.TOOL_UPDATED));
                assertEquals(EventType.RUN_FINISHED, events.getLast().type());
                for (int index = 0; index < events.size(); index++) { assertEquals(index + 1, events.get(index).sequence()); assertEquals(runtime.id, events.get(index).source()); }
            }
        }
    }

    @Test void bothProvidersReceiveOrderedOriginalImageBytesAndRetainApprovalBoundaries() throws Exception {
        for (String provider : List.of("claude", "opencode")) {
            Project project = project();
            try (ExternalRuntime runtime = runtime(provider, "images"); RuntimeSession session = runtime.openSession(new SessionRequest(project))) {
                assertTrue(runtime.descriptor().capabilities().contains(RuntimeCapability.IMAGE_INPUT));
                if (!supported(provider)) { assertUnsupportedWithoutLaunching(session); continue; }
                var images = List.of(image("png", 0x134567), image("jpeg", 0x987654));
                String task = "Review both screenshots 中文";
                List<RuntimeEvent> events = new ArrayList<>();
                int[] approvals = {0};
                var run = session.executeWithImages(new RunRequest(UUID.randomUUID(), task), images,
                        events::add, CancellationToken.NONE, (approval, token) -> {
                            assertEquals("fileChange", approval.operation());
                            approvals[0]++;
                            return true;
                        });
                assertEquals(RunState.SUCCEEDED, run.state(), provider);
                assertEquals(1, approvals[0]);
                assertEquals("verified\n", Files.readString(project.workspace().resolve("result.txt")));
                var receipt = JsonProcess.JSON.readTree(Files.readString(project.workspace().resolve("fixture-image-receipt.json")));
                assertEquals(task, receipt.path("text").asText());
                assertEquals(images.size(), receipt.path("images").size());
                for (int i = 0; i < images.size(); i++) {
                    var expected = images.get(i);
                    var received = receipt.path("images").get(i);
                    assertEquals(expected.sha256(), received.path("sha256").asText());
                    assertEquals(expected.mediaType(), received.path("mime").asText());
                    assertEquals(expected.byteCount(), received.path("size").asInt());
                    String encoded = java.util.Base64.getEncoder().encodeToString(expected.bytes());
                    assertTrue(events.stream().noneMatch(event -> event.toString().contains(encoded)));
                }
                assertEquals(EventType.RUN_FINISHED, events.getLast().type());
            }
        }
    }

    @Test void opencodeMustExplicitlyAdvertiseBooleanImageCapabilityBeforeCreatingSessionOrSubmittingTask() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(supported("opencode"));
        for (String scenario : List.of("images-no-capability", "images-false-capability", "images-invalid-capability")) {
            Project project = project();
            List<RuntimeEvent> events = new ArrayList<>();
            try (ExternalRuntime runtime = runtime("opencode", scenario); var session = runtime.openSession(new SessionRequest(project))) {
                var result = session.executeWithImages(new RunRequest(UUID.randomUUID(), "Image task"),
                        List.of(image("png", 0x112233)), events::add, CancellationToken.NONE,
                        (approval, token) -> fail("Unnegotiated image input must not request tool approval"));
                assertEquals(RunState.FAILED, result.state(), scenario);
                assertFalse(Files.exists(project.workspace().resolve("fixture-session-created")));
                assertFalse(Files.exists(project.workspace().resolve("fixture-image-receipt.json")));
                assertTrue(events.stream().noneMatch(event -> event.type() == EventType.RUNTIME_STARTED));
                var terminal = assertInstanceOf(EventPayload.RunFinished.class, events.getLast().payload());
                assertTrue(terminal.summary().contains("no task was submitted"));
            }
        }
    }

    @Test void imageInputDoesNotBypassRequiredClaudeHooksOrOpenCodeGuard() throws Exception {
        for (String[] setup : List.of(new String[]{"claude", "unsafe-hooks"}, new String[]{"opencode", "images-missing-guard"})) {
            Project project = project();
            if (!supported(setup[0])) continue;
            List<RuntimeEvent> events = new ArrayList<>();
            try (ExternalRuntime runtime = runtime(setup[0], setup[1]); var session = runtime.openSession(new SessionRequest(project))) {
                var run = session.executeWithImages(new RunRequest(UUID.randomUUID(), "Protected image task"),
                        List.of(image("png", 0x102030)), events::add, CancellationToken.NONE,
                        (approval, token) -> fail("Missing guard cannot request approval"));
                assertEquals(RunState.FAILED, run.state());
                assertFalse(Files.exists(project.workspace().resolve("result.txt")));
                assertTrue(events.stream().noneMatch(event -> event.type() == EventType.RUNTIME_STARTED));
            }
        }
    }

    private static RunImage image(String format, int color) throws Exception {
        var raster = new java.awt.image.BufferedImage(16, 16, java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < raster.getHeight(); y++) for (int x = 0; x < raster.getWidth(); x++) raster.setRGB(x, y, color ^ (x * 33 + y));
        var output = new java.io.ByteArrayOutputStream();
        assertTrue(javax.imageio.ImageIO.write(raster, format, output));
        byte[] bytes = output.toByteArray();
        return new RunImage(UUID.randomUUID(), "sample." + format, "image/" + format,
                java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)), bytes);
    }

    @Test void deniedAndEscapingChangesNeverWriteAndNeverReceiveAnOutOfScopeApproval() throws Exception {
        for (String provider : List.of("claude", "opencode")) for (String scenario : List.of("normal", "escape")) {
            Project project = project();
            try (ExternalRuntime runtime = runtime(provider, scenario); RuntimeSession session = runtime.openSession(new SessionRequest(project))) {
                if (!supported(provider)) { assertUnsupportedWithoutLaunching(session); continue; }
                int[] called = {0};
                session.execute(new RunRequest(UUID.randomUUID(), "Denied task"), ignored -> {}, CancellationToken.NONE, (request, token) -> { called[0]++; return false; });
                assertEquals(scenario.equals("escape") ? 0 : 1, called[0]);
                assertFalse(Files.exists(project.workspace().resolve("result.txt"))); assertFalse(Files.exists(project.workspace().getParent().resolve("outside.txt")));
            }
        }
    }

    @Test void missingGuardUnexpectedSessionAndProcessDeathCannotSucceed() throws Exception {
        for (String[] scenario : List.of(new String[]{"claude", "unsafe-hooks"}, new String[]{"opencode", "missing-guard"},
                new String[]{"claude", "wrong-session"}, new String[]{"claude", "crash"}, new String[]{"opencode", "crash"})) {
            Project project = project();
            try (ExternalRuntime runtime = runtime(scenario[0], scenario[1]); RuntimeSession session = runtime.openSession(new SessionRequest(project))) {
                var run = session.execute(new RunRequest(UUID.randomUUID(), "Failure task"), ignored -> {}, CancellationToken.NONE, (request, token) -> true);
                assertEquals(RunState.FAILED, run.state(), scenario[0] + ":" + scenario[1]);
            }
        }
    }

    @Test void cancellationIsTerminalOnlyAfterTheOwnedProviderStops() throws Exception {
        for (String provider : List.of("claude", "opencode")) {
            Project project = project();
            try (ExternalRuntime runtime = runtime(provider, "wait"); RuntimeSession session = runtime.openSession(new SessionRequest(project))) {
                if (!supported(provider)) { assertUnsupportedWithoutLaunching(session); continue; }
                CancellationSource cancellation = new CancellationSource(); CountDownLatch started = new CountDownLatch(1); long[] pid = {0};
                var future = CompletableFuture.supplyAsync(() -> session.execute(new RunRequest(UUID.randomUUID(), "Wait"), event -> {
                    if (event.payload() instanceof EventPayload.RuntimeStarted process) { pid[0] = process.processId(); started.countDown(); }
                }, cancellation));
                assertTrue(started.await(10, TimeUnit.SECONDS)); cancellation.cancel();
                assertEquals(RunState.CANCELED, future.get(10, TimeUnit.SECONDS).state());
                assertFalse(ProcessHandle.of(pid[0]).map(ProcessHandle::isAlive).orElse(false));
            }
        }
    }

    @Test void observerFailureIsPropagatedInsteadOfReportedAsSuccess() throws Exception {
        Project project = project();
        try (ExternalRuntime runtime = runtime("claude", "normal"); RuntimeSession session = runtime.openSession(new SessionRequest(project))) {
            IllegalStateException failure = new IllegalStateException("observer failure");
            assertSame(failure, assertThrows(IllegalStateException.class, () -> session.execute(new RunRequest(UUID.randomUUID(), "Task"), event -> { throw failure; }, CancellationToken.NONE)));
        }
    }

    @Test void cancellationStopsAProviderThatNeverReadsALargeRequest() throws Exception {
        Project project = project();
        try (ExternalRuntime runtime = runtime("claude", "blocked-input"); RuntimeSession session = runtime.openSession(new SessionRequest(project))) {
            if (!supported("claude")) { assertUnsupportedWithoutLaunching(session); return; }
            CancellationSource cancellation = new CancellationSource(); CountDownLatch started = new CountDownLatch(1); long[] pid = {0};
            var future = CompletableFuture.supplyAsync(() -> session.execute(new RunRequest(UUID.randomUUID(), "x".repeat(1024 * 1024)), event -> {
                if (event.payload() instanceof EventPayload.RuntimeStarted process) { pid[0] = process.processId(); started.countDown(); }
            }, cancellation));
            assertTrue(started.await(10, TimeUnit.SECONDS));
            Thread.sleep(150); // Let the write fill the OS pipe; this fixture deliberately never reads it.
            assertFalse(future.isDone());
            cancellation.cancel();
            assertEquals(RunState.CANCELED, future.get(6, TimeUnit.SECONDS).state());
            assertFalse(ProcessHandle.of(pid[0]).map(ProcessHandle::isAlive).orElse(false));
        }
    }

    @Test void workspaceBoundaryRejectsMetadataSymlinksAndRelativeTraversal() throws Exception {
        Project project = project(); WorkspaceBoundary boundary = new WorkspaceBoundary(project.workspace());
        assertThrows(java.io.IOException.class, () -> boundary.path("../other", true));
        assertThrows(java.io.IOException.class, () -> boundary.path(".git/config", true));
        assertThrows(java.io.IOException.class, () -> boundary.path(".env", false));
        assertThrows(java.io.IOException.class, () -> boundary.path("~/private", true));
        assertThrows(java.io.IOException.class, () -> boundary.path("local:/private", true));
        assertThrows(java.io.IOException.class, () -> boundary.path(".git./config", true));
        assertThrows(java.io.IOException.class, () -> boundary.path("source.txt:private", true));
        assertEquals(project.workspace().resolve("src/new.txt"), boundary.path("src/new.txt", true));
        Path privateFile = Files.writeString(temporary.resolve("private.txt"), "private");
        try {
            Files.createLink(project.workspace().resolve("alias.txt"), privateFile);
            assertThrows(java.io.IOException.class, () -> boundary.path("alias.txt", false));
            assertThrows(java.io.IOException.class, () -> boundary.path("alias.txt", true));
            assertEquals("private", Files.readString(privateFile));
        } catch (UnsupportedOperationException | java.nio.file.FileSystemException unsupported) { /* Filesystem may not support hard links. */ }
        try {
            Files.createSymbolicLink(project.workspace().resolve("linked"), temporary);
            assertThrows(java.io.IOException.class, () -> boundary.path("linked/file", true));
        } catch (UnsupportedOperationException | java.nio.file.FileSystemException unsupported) { /* Windows developer mode may be absent. Other boundary checks remain exercised. */ }
    }
}
