package io.execvori.server;

import io.execvori.runtime.spi.AgentRuntime;
import io.execvori.runtime.spi.RuntimeAvailability;
import io.execvori.runtime.spi.RuntimeDescriptor;
import io.execvori.runtime.spi.RuntimeSession;
import io.execvori.runtime.spi.SessionRequest;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Installation discovery only: never launches a CLI, reads credentials or advertises execution. */
final class PendingProviderRuntime implements AgentRuntime {
    private final RuntimeDescriptor descriptor;
    private final String executable;

    PendingProviderRuntime(String id, String name, String executable) {
        this.descriptor = new RuntimeDescriptor(id, name, "discovery-only", Set.of());
        this.executable = executable;
    }

    @Override public RuntimeDescriptor descriptor() { return descriptor; }

    @Override public RuntimeAvailability availability() {
        boolean windows = File.separatorChar == '\\';
        boolean detected = detectedOnPath(executable, System.getenv("PATH"), windows);
        return new RuntimeAvailability(descriptor.id(), false, "unverified",
                (detected ? "Executable detected on server PATH. " : "Executable not detected on server PATH. ")
                + "Execution disabled: provider protocol and isolation acceptance pending.");
    }

    static boolean detectedOnPath(String executable, String path, boolean windows) {
        if (path == null || path.isBlank()) return false;
        List<String> names = windows
                ? List.of(executable + ".exe", executable + ".cmd", executable + ".bat")
                : List.of(executable);
        for (String entry : path.split(Pattern.quote(windows ? ";" : ":"), -1)) {
            try {
                Path directory = Path.of(entry);
                if (!directory.isAbsolute()) continue; // never probe the working directory implicitly
                for (String name : names) {
                    Path candidate = directory.resolve(name);
                    if (Files.isRegularFile(candidate) && (windows || Files.isExecutable(candidate))) return true;
                }
            } catch (InvalidPathException | SecurityException ignored) { }
        }
        return false;
    }

    @Override public RuntimeSession openSession(SessionRequest request) {
        throw new IllegalStateException("Provider is discovery-only; execution is disabled");
    }

    @Override public void close() { }
}
