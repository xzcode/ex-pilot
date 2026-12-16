package io.execvori.server;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class WorkspacePtyTest {
    @TempDir Path directory;

    @Test void outputCursorsPreserveBytesAndReportEviction() {
        var ring = new WorkspacePty.OutputWindow(5);
        byte[] first = new byte[]{0, 1, 2};
        ring.append(first, first.length);
        assertArrayEquals(first, ring.read(0, 5).bytes());
        byte[] next = new byte[]{3, 4, 5, 6};
        ring.append(next, next.length);
        var old = ring.read(0, 2);
        assertTrue(old.truncated());
        assertEquals(2, old.offset());
        assertEquals(4, old.nextOffset());
        assertEquals(7, old.endOffset());
        assertArrayEquals(new byte[]{2, 3}, old.bytes());
        assertArrayEquals(new byte[]{4, 5, 6}, ring.read(old.nextOffset(), 5).bytes());
        assertThrows(IllegalArgumentException.class, () -> ring.read(8, 1));
        assertThrows(IllegalArgumentException.class, () -> ring.read(7, 0));
        ring.append(new byte[]{7, 8, 9, 10, 11, 12, 13}, 7);
        assertArrayEquals(new byte[]{9, 10, 11, 12, 13}, ring.read(0, 5).bytes());
    }

    @Test void validatesSizeAndDoesNotStartRelativeExecutable() {
        assertThrows(IllegalArgumentException.class, () -> new WorkspacePty.Size(0, 24));
        assertThrows(IllegalArgumentException.class, () -> new WorkspacePty.Size(80, 201));
        assertThrows(IllegalArgumentException.class, () ->
                WorkspacePty.start(directory.toRealPath(), List.of("sh"), Map.of(), new WorkspacePty.Size(80, 24)));
    }

    @Test @EnabledOnOs({OS.LINUX, OS.MAC})
    void realUnixPtyCarriesInputOutputResizeAndExit() throws Exception {
        var command = List.of("/bin/sh", "-c",
                "test -t 0 && test -t 1 || exit 91; printf 'READY\\n'; IFS= read -r value; "
                        + "printf 'VALUE:%s\\n' \"$value\"; stty size; exit 7");
        try (var pty = WorkspacePty.start(directory.toRealPath(), command, unixEnvironment(),
                new WorkspacePty.Size(80, 24))) {
            assertTrue(pty.processId() > 0);
            assertTrue(pty.rootAlive());
            var transcript = new Transcript();
            await(pty, transcript, s -> s.contains("READY"));
            assertThrows(IllegalArgumentException.class, () -> pty.write(new byte[0]));
            assertThrows(IllegalArgumentException.class, () -> pty.write(new byte[WorkspacePty.MAX_INPUT_BYTES + 1]));
            pty.resize(new WorkspacePty.Size(97, 31));
            pty.write("hello-pty\r".getBytes(StandardCharsets.UTF_8));
            await(pty, transcript, s -> s.contains("VALUE:hello-pty") && s.contains("31 97"));
            awaitExit(pty, transcript, 7);
            assertFalse(pty.rootAlive());
        }
    }

    @Test @EnabledOnOs({OS.LINUX, OS.MAC})
    void realUnixPtyCanStopAWaitingRoot() throws Exception {
        var pty = WorkspacePty.start(directory.toRealPath(),
                List.of("/bin/sh", "-c", "printf 'WAITING\\n'; IFS= read -r value"),
                unixEnvironment(), new WorkspacePty.Size(80, 24));
        try {
            await(pty, new Transcript(), s -> s.contains("WAITING"));
            pty.close();
            assertFalse(pty.rootAlive());
            assertThrows(java.io.IOException.class, () -> pty.write(new byte[]{1}));
        } finally { pty.close(); }
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void realWindowsPtyCarriesInputOutputResizeAndExit() throws Exception {
        String cmd = Path.of(System.getenv("SystemRoot"), "System32", "cmd.exe").toString();
        Map<String, String> env = new HashMap<>(System.getenv());
        try (var pty = WorkspacePty.start(directory.toRealPath(),
                List.of(cmd, "/D", "/Q", "/V:ON"), env, new WorkspacePty.Size(80, 24))) {
            var transcript = new Transcript();
            pty.resize(new WorkspacePty.Size(97, 31));
            pty.write("echo REAL-PTY-WINDOWS\r".getBytes(StandardCharsets.UTF_8));
            await(pty, transcript, s -> s.contains("REAL-PTY-WINDOWS"));
            pty.write("exit /b 7\r".getBytes(StandardCharsets.UTF_8));
            awaitExit(pty, transcript, 7);
            assertFalse(pty.rootAlive());
        }
    }

    private static Map<String, String> unixEnvironment() {
        return Map.of("PATH", "/usr/bin:/bin", "TERM", "xterm-256color", "LANG", "C");
    }

    private static final class Transcript {
        long cursor;
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        String consume(WorkspacePty pty) {
            var page = pty.read(cursor, WorkspacePty.MAX_PAGE_BYTES);
            assertFalse(page.truncated());
            assertFalse(page.readFailed());
            cursor = page.nextOffset();
            bytes.writeBytes(page.bytes());
            return bytes.toString(StandardCharsets.UTF_8);
        }
    }

    private static void await(WorkspacePty pty, Transcript transcript, Predicate<String> expected)
            throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (expected.test(transcript.consume(pty))) return;
            Thread.sleep(20);
        }
        fail("Expected PTY output did not arrive: " + transcript.consume(pty));
    }

    private static void awaitExit(WorkspacePty pty, Transcript transcript, int expected) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            transcript.consume(pty);
            var state = pty.read(transcript.cursor, 1);
            if (state.exitCode() != null && state.streamEnded()) {
                assertEquals(expected, state.exitCode());
                return;
            }
            Thread.sleep(20);
        }
        fail("Terminal root did not exit and drain");
    }
}
