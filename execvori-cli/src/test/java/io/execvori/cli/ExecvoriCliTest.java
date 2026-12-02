package io.execvori.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExecvoriCliTest {
    @Test
    void helpAndVersionWorkWithoutNetworkOrServer() {
        Result help = execute("--help");
        assertEquals(0, help.status());
        assertTrue(help.stdout().contains("demo [--prompt <text>]"));
        Result version = execute("--version");
        assertEquals(0, version.status());
        assertTrue(version.stdout().contains("Execvori EX 0.11.0-SNAPSHOT (M11 candidate)"));
    }

    @Test
    void discoveryAndDemoDescribeActualStubExecution() {
        Result runtimes = execute("runtimes");
        assertEquals(0, runtimes.status());
        assertTrue(runtimes.stdout().contains("stub\t"));
        Result demo = execute("demo", "--prompt", "Verify M0");
        assertEquals(0, demo.status());
        assertTrue(demo.stdout().contains("Runtime: stub"));
        assertTrue(demo.stdout().contains("TEXT_DELTA"));
        assertTrue(demo.stdout().contains("State: SUCCEEDED"));
        assertTrue(demo.stdout().contains("no model, shell commands, or persistent state"));
        assertTrue(demo.stderr().isEmpty());
    }

    @Test
    void invalidCommandsAndMissingArgumentsReturnUsageFailure() {
        for (String[] arguments : new String[][] {{"missing"}, {"version", "extra"}, {"demo", "--prompt"},
                {"demo", "--provider", "codex"}, {"demo", "--prompt", " "}}) {
            Result result = execute(arguments);
            assertEquals(2, result.status());
            assertTrue(result.stderr().contains("Error:"));
            assertTrue(result.stdout().isEmpty());
        }
    }

    @Test
    void doctorReportsVolatileStorageAndNoProviderIntegration() {
        Result result = execute("doctor");
        assertEquals(0, result.status());
        assertTrue(result.stdout().contains("Local demo storage: IN_MEMORY (not persisted)"));
        assertTrue(result.stdout().contains("runtimes status"));
    }

    @Test
    void canceledDemoReportsNonzeroExitStatus() {
        boolean wasInterrupted = Thread.currentThread().isInterrupted();
        try {
            Thread.currentThread().interrupt();
            Result result = execute("demo");
            assertEquals(1, result.status());
            assertTrue(result.stdout().contains("State: CANCELED"));
        } finally {
            Thread.interrupted();
            if (wasInterrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Test
    void mainWritesUtf8EvenWhenNativeConsoleEncodingIsWindows1252(@TempDir Path temporary) throws Exception {
        String executable = System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith("windows")
                ? "java.exe" : "java";
        String java = Path.of(System.getProperty("java.home"), "bin", executable).toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Path stdout = temporary.resolve("help.stdout"), stderr = temporary.resolve("help.stderr");
        // Capture without a bounded pipe so a longer help message cannot block process exit.
        Process process = new ProcessBuilder(java, "-Dstdout.encoding=windows-1252",
                "-Dstderr.encoding=windows-1252", "-cp", classpath,
                ExecvoriCli.class.getName(), "--help")
                .redirectOutput(stdout.toFile()).redirectError(stderr.toFile()).start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "CLI help subprocess timed out");
            byte[] output = Files.readAllBytes(stdout);
            byte[] errors = Files.readAllBytes(stderr);
            String help = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(output)).toString();
            assertEquals(0, process.exitValue(), new String(errors, StandardCharsets.UTF_8));
            assertTrue(help.contains(" — local M11 candidate command line"));
            assertTrue(help.contains("demo [--prompt <text>]"));
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
            }
            process.getInputStream().close();
            process.getErrorStream().close();
            process.getOutputStream().close();
        }
    }

    private static Result execute(String... arguments) {
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        int status = new ExecvoriCli().run(arguments, new PrintWriter(out), new PrintWriter(err));
        return new Result(status, out.toString(), err.toString());
    }

    private record Result(int status, String stdout, String stderr) {}
}
