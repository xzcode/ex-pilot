package io.execvori.server;

import static org.junit.jupiter.api.Assertions.*;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PendingProviderRuntimeTest {
    @TempDir Path directory;

    @Test void discoveryNeverRunsAnExecutableOrEnablesExecution() throws Exception {
        boolean windows = File.separatorChar == '\\';
        Path fake = Files.writeString(directory.resolve(windows ? "claude.cmd" : "claude"),
                "This is intentionally not an executable program");
        if (!windows) assertTrue(fake.toFile().setExecutable(true));
        assertTrue(PendingProviderRuntime.detectedOnPath("claude", directory.toString(), windows));
        assertFalse(PendingProviderRuntime.detectedOnPath("claude", "", windows));
        assertFalse(PendingProviderRuntime.detectedOnPath("claude", ".", windows));
        var candidate = new PendingProviderRuntime("claude-code", "Claude Code", "claude");
        assertFalse(candidate.availability().available());
        assertTrue(candidate.descriptor().capabilities().isEmpty());
        assertThrows(IllegalStateException.class, () -> candidate.openSession(null));
    }
}
