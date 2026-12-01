package io.execvori.runtime.nativeapi;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.execvori.runtime.spi.CancellationSource;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.EventPayload;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class NativeToolsTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path temporary;

    private Path workspace() throws Exception { return Files.createTempDirectory(temporary, "workspace-").toRealPath(); }
    private NativeTools tools(Path workspace) { return new NativeTools(workspace, Map.of(), Duration.ofSeconds(10), 16384, 65536); }
    private NativeModel.ToolCall call(String name, Map<String, String> arguments) throws Exception {
        return new NativeModel.ToolCall("call_1", name, JSON.writeValueAsString(arguments));
    }
    private boolean supported(Path path) {
        org.junit.jupiter.api.Assumptions.assumeTrue(NativeTools.supportsWorkspace(path),
                "Native file execution requires POSIX link counts and SecureDirectoryStream");
        return true;
    }
    private List<String> command(String scenario) throws Exception {
        Path java = Path.of(System.getProperty("java.home"), "bin", System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toRealPath();
        return List.of(java.toString(), "-cp", System.getProperty("java.class.path"), NativeCommandFixture.class.getName(), scenario);
    }

    @Test void reviewedWriteReadAndDirectoryListingExposeBoundedEvidence() throws Exception {
        Path root = workspace(); if (!supported(root)) return;
        Files.createDirectory(root.resolve("src")); Files.writeString(root.resolve("before.txt"), "old\n");
        Files.writeString(root.resolve(".env"), "private"); Files.createDirectory(root.resolve(".git"));
        List<EventPayload> events = new ArrayList<>();
        try (NativeTools tools = tools(root)) {
            List<String> exposed = tools.definitions().stream().map(NativeModel.ToolDefinition::name).toList();
            assertEquals(List.of("list_files", "read_file", "write_file"), exposed);
            var result = tools.execute(call("write_file", Map.of("path", "before.txt", "content", "approved\n")), (approval, token) -> {
                assertEquals("fileChange", approval.operation()); assertEquals("call_1", approval.providerRequestId());
                assertTrue(approval.description().contains("Before [existing]:\nold\n"));
                assertTrue(approval.description().contains("After:\napproved\n")); return true;
            }, CancellationToken.NONE, events::add);
            assertFalse(result.error()); assertEquals("approved\n", Files.readString(root.resolve("before.txt")));
            EventPayload.Artifact artifact = (EventPayload.Artifact) events.getFirst();
            JsonNodeAssertions.assertArtifact(artifact.content());
            assertEquals("approved\n", tools.execute(call("read_file", Map.of("path", "before.txt")), (a, c) -> fail("Read needs no mutation approval"),
                    CancellationToken.NONE, events::add).content());
            var listed = tools.execute(call("list_files", Map.of("path", ".")), (a, c) -> fail(), CancellationToken.NONE, events::add);
            assertTrue(listed.content().contains("before.txt")); assertTrue(listed.content().contains("src"));
            assertFalse(listed.content().contains(".env")); assertFalse(listed.content().contains(".git"));
            assertFalse(listed.truncated());
        }
    }

    @Test void denialChangedContentsAndChangedParentCannotConsumeAnOldApproval() throws Exception {
        Path root = workspace(); if (!supported(root)) return;
        Path file = Files.writeString(root.resolve("file.txt"), "before");
        try (NativeTools tools = tools(root)) {
            var call = call("write_file", Map.of("path", "file.txt", "content", "after"));
            assertTrue(tools.execute(call, (a, c) -> false, CancellationToken.NONE, event -> fail()).error());
            assertEquals("before", Files.readString(file));
            assertTrue(tools.execute(call, (a, c) -> {
                try { Files.writeString(file, "concurrent"); } catch (Exception failure) { throw new AssertionError(failure); }
                return true;
            }, CancellationToken.NONE, event -> fail()).error());
            assertEquals("concurrent", Files.readString(file));
            Path folder = Files.createDirectory(root.resolve("src"));
            var create = call("write_file", Map.of("path", "src/new.txt", "content", "after"));
            assertTrue(tools.execute(create, (a, c) -> {
                try { Files.move(folder, root.resolve("renamed")); Files.createDirectory(folder); }
                catch (Exception failure) { throw new AssertionError(failure); } return true;
            }, CancellationToken.NONE, event -> fail()).error());
            assertFalse(Files.exists(folder.resolve("new.txt"))); assertFalse(Files.exists(root.resolve("renamed/new.txt")));
        }
    }

    @Test void invalidBatchMembersAreRejectedBeforeApprovalsAndLinksAreNeverFollowed() throws Exception {
        Path root = workspace(); if (!supported(root)) return;
        Path privateFile = Files.writeString(temporary.resolve("private.txt"), "private");
        Files.createSymbolicLink(root.resolve("linked"), temporary);
        Files.createLink(root.resolve("hard.txt"), privateFile);
        try (NativeTools tools = tools(root)) {
            for (String path : List.of("../private.txt", "/etc/passwd", ".git/config", ".env.local", "a/../b", "a\\b", "a:stream", "src//a", "AGENTS.md")) {
                assertThrows(NativeTools.ToolException.class, () -> tools.validate(call("write_file", Map.of("path", path, "content", "changed"))), path);
            }
            for (String path : List.of("linked/private.txt", "hard.txt")) {
                assertThrows(NativeTools.ToolException.class, () -> tools.execute(call("read_file", Map.of("path", path)), (a, c) -> fail(), CancellationToken.NONE, event -> fail()));
                assertThrows(NativeTools.ToolException.class, () -> tools.execute(call("write_file", Map.of("path", path, "content", "changed")), (a, c) -> fail(), CancellationToken.NONE, event -> fail()));
            }
            for (String arguments : List.of("{\"path\":\"a\",\"path\":\"b\"}", "{\"path\":\"a\"}{}", "{\"path\":1}", "{\"path\":\"a\",\"extra\":\"x\"}"))
                assertThrows(NativeTools.ToolException.class, () -> tools.validate(new NativeModel.ToolCall("id", "read_file", arguments)));
            assertEquals("private", Files.readString(privateFile));
        }
    }

    @Test void byteLimitsInvalidUtf8AndMissingParentsAreRefused() throws Exception {
        Path root = workspace(); if (!supported(root)) return;
        Files.write(root.resolve("binary.txt"), new byte[]{(byte) 0xff, 0});
        try (NativeTools tools = tools(root)) {
            assertThrows(NativeTools.ToolException.class, () -> tools.validate(call("write_file", Map.of("path", "large.txt", "content", "测".repeat(6000)))));
            assertThrows(NativeTools.ToolException.class, () -> tools.execute(call("read_file", Map.of("path", "binary.txt")), (a, c) -> fail(), CancellationToken.NONE, event -> fail()));
            assertThrows(NativeTools.ToolException.class, () -> tools.execute(call("write_file", Map.of("path", "missing/new.txt", "content", "x")), (a, c) -> fail(), CancellationToken.NONE, event -> fail()));
            assertFalse(Files.exists(root.resolve("missing")));
        }
    }

    @Test void cancellationWhileWaitingForApprovalNeverWrites() throws Exception {
        Path root = workspace(); if (!supported(root)) return;
        CancellationSource cancellation = new CancellationSource();
        try (NativeTools tools = tools(root)) {
            assertThrows(CancellationException.class, () -> tools.execute(call("write_file", Map.of("path", "new.txt", "content", "approved")),
                    (a, c) -> { cancellation.cancel(); return true; }, cancellation, event -> fail()));
            assertFalse(Files.exists(root.resolve("new.txt")));
        }
    }

    @Test void namedCommandsRequireExactApprovalAndRunOnlyTheirFixedArgv() throws Exception {
        Path root = workspace(); if (!supported(root)) return;
        List<String> argv = command("normal"); List<EventPayload> events = new ArrayList<>();
        try (NativeTools tools = new NativeTools(root, Map.of("verify", argv), Duration.ofSeconds(10), 16384, 65536)) {
            assertEquals("run_command", tools.definitions().getLast().name());
            var call = call("run_command", Map.of("name", "verify"));
            assertTrue(tools.execute(call, (a, c) -> false, CancellationToken.NONE, event -> fail()).error());
            assertFalse(Files.exists(root.resolve("command-result.txt")));
            assertThrows(NativeTools.ToolException.class, () -> tools.validate(call("run_command", Map.of("name", "verify", "args", "unexpected"))));
            var result = tools.execute(call, (a, c) -> {
                assertEquals("commandExecution", a.operation()); assertTrue(a.description().contains("without an OS sandbox"));
                assertTrue(a.description().contains("Exact argv (JSON):")); assertTrue(a.description().contains("Executable SHA-256:"));
                assertTrue(a.description().contains(root.toString())); return true;
            }, CancellationToken.NONE, events::add);
            assertFalse(result.error()); assertEquals(0, result.exitCode()); assertFalse(result.truncated());
            assertTrue(result.content().contains("verified-command-output"));
            assertTrue(result.content().contains("environment=LANG,LC_ALL,PATH"));
            assertEquals("configured-only\n", Files.readString(root.resolve("command-result.txt")));
            long pid = ((EventPayload.RuntimeStarted) events.getFirst()).processId();
            assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false));
        }
    }

    @Test void commandCancellationStopsTheOwnedProcessAndObservedChild() throws Exception {
        Path root = workspace(); if (!supported(root)) return;
        CancellationSource cancellation = new CancellationSource(); CountDownLatch started = new CountDownLatch(1); long[] pid = {0};
        try (NativeTools tools = new NativeTools(root, Map.of("wait", command("child")), Duration.ofSeconds(20), 16384, 65536)) {
            var request = call("run_command", Map.of("name", "wait"));
            CompletableFuture<NativeTools.ToolResult> future = CompletableFuture.supplyAsync(() -> tools.execute(request,
                    (a, c) -> true, cancellation, event -> { if (event instanceof EventPayload.RuntimeStarted start) { pid[0] = start.processId(); started.countDown(); } }));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            while (!Files.exists(root.resolve("child.pid")) && System.nanoTime() < deadline) Thread.sleep(10);
            assertTrue(Files.exists(root.resolve("child.pid")));
            long child = Long.parseLong(Files.readString(root.resolve("child.pid")));
            Thread.sleep(50); // Allow the independent ownership watcher to observe the synthetic child.
            cancellation.cancel();
            var failure = assertThrows(java.util.concurrent.ExecutionException.class, () -> future.get(5, TimeUnit.SECONDS));
            assertInstanceOf(CancellationException.class, failure.getCause());
            assertFalse(ProcessHandle.of(pid[0]).map(ProcessHandle::isAlive).orElse(false));
            assertFalse(ProcessHandle.of(child).map(ProcessHandle::isAlive).orElse(false));
        }
    }

    @Test void deadlineOutputLimitAndNonzeroExitRemainExplicit() throws Exception {
        Path root = workspace(); if (!supported(root)) return;
        long[] pid = {0};
        try (NativeTools tools = new NativeTools(root, Map.of("wait", command("wait")), Duration.ofMillis(250), 16384, 65536)) {
            assertThrows(NativeTools.ToolException.class, () -> tools.execute(call("run_command", Map.of("name", "wait")), (a, c) -> true,
                    CancellationToken.NONE, event -> { if (event instanceof EventPayload.RuntimeStarted start) pid[0] = start.processId(); }));
            assertFalse(ProcessHandle.of(pid[0]).map(ProcessHandle::isAlive).orElse(false));
        }
        try (NativeTools tools = new NativeTools(root, Map.of("flood", command("flood"), "fail", command("fail")), Duration.ofSeconds(10), 16384, 1024)) {
            var flooded = tools.execute(call("run_command", Map.of("name", "flood")), (a, c) -> true, CancellationToken.NONE, event -> {});
            assertTrue(flooded.truncated()); assertTrue(flooded.content().length() <= 1024); assertEquals(0, flooded.exitCode());
            var failed = tools.execute(call("run_command", Map.of("name", "fail")), (a, c) -> true, CancellationToken.NONE, event -> {});
            assertTrue(failed.error()); assertEquals(7, failed.exitCode()); assertEquals("controlled-failure\n", failed.content());
        }
    }

    @Test void observerFailureStopsItsOwnedCommandAndIsPropagatedUnchanged() throws Exception {
        Path root = workspace(); if (!supported(root)) return;
        long[] pid = {0}; IllegalStateException expected = new IllegalStateException("synthetic observer failure");
        try (NativeTools tools = new NativeTools(root, Map.of("wait", command("wait")), Duration.ofSeconds(10), 16384, 65536)) {
            assertSame(expected, assertThrows(IllegalStateException.class, () -> tools.execute(call("run_command", Map.of("name", "wait")),
                    (a, c) -> true, CancellationToken.NONE, event -> { pid[0] = ((EventPayload.RuntimeStarted) event).processId(); throw expected; })));
            assertFalse(ProcessHandle.of(pid[0]).map(ProcessHandle::isAlive).orElse(false));
        }
    }

    private static final class JsonNodeAssertions {
        static void assertArtifact(String content) throws Exception {
            var node = JSON.readTree(content); assertEquals("old\n", node.path("before").asText());
            assertEquals("approved\n", node.path("after").asText()); assertEquals(64, node.path("afterSha256").asText().length());
        }
    }
}
