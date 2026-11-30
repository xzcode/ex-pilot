package io.execvori.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.PrintWriter;
import java.io.StringWriter;
import org.junit.jupiter.api.Test;

class ExecvoriCliTest {
    @Test
    void helpAndVersionWorkWithoutNetworkOrServer() {
        Result help = execute("--help");
        assertEquals(0, help.status());
        assertTrue(help.stdout().contains("demo [--prompt <text>]"));
        Result version = execute("--version");
        assertEquals(0, version.status());
        assertTrue(version.stdout().contains("Execvori EX 0.1.0-SNAPSHOT (M0)"));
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
        assertTrue(result.stdout().contains("Storage: IN_MEMORY (not persisted)"));
        assertTrue(result.stdout().contains("External providers: not implemented"));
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

    private static Result execute(String... arguments) {
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        int status = new ExecvoriCli().run(arguments, new PrintWriter(out), new PrintWriter(err));
        return new Result(status, out.toString(), err.toString());
    }

    private record Result(int status, String stdout, String stderr) {}
}
