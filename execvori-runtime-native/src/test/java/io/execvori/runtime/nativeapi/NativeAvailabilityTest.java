package io.execvori.runtime.nativeapi;

import static org.junit.jupiter.api.Assertions.*;

import io.execvori.domain.Project;
import io.execvori.runtime.spi.SessionRequest;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A passing refusal check is distinct from skipped unsupported file-execution tests. */
class NativeAvailabilityTest {
    @TempDir Path workspace;

    @Test void discoveryChecksActualSecureDirectorySupportWithoutOpeningAModel() throws Exception {
        boolean hostSupportsFiles = NativeTools.supportsWorkspace(Path.of("").toAbsolutePath().toRealPath());
        try (NativeRuntime runtime = new NativeRuntime(NativeRuntimeTest.options(8, 24, 1000),
                () -> fail("Local capability discovery must not create a model exchange"))) {
            var availability = runtime.availability();
            assertEquals(hostSupportsFiles, availability.available());
            if (!hostSupportsFiles) {
                assertTrue(availability.message().contains("POSIX"));
                assertThrows(IllegalStateException.class, () -> runtime.openSession(new SessionRequest(
                        new Project(UUID.randomUUID(), "Unsupported fixture", workspace, Instant.now()))));
            }
            if (!NativeTools.supportsWorkspace(workspace.toRealPath())) {
                assertThrows(NativeTools.ToolException.class, () -> new NativeTools(workspace.toRealPath(),
                        java.util.Map.of(), java.time.Duration.ofSeconds(1), 16384, 1024));
            }
        }
    }
}
