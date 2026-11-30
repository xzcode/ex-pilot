package io.execvori.control;

import io.execvori.domain.Project;
import io.execvori.domain.Run;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.RunRequest;
import io.execvori.runtime.spi.RuntimeDescriptor;
import io.execvori.runtime.spi.RuntimeEvent;
import io.execvori.runtime.spi.RuntimeSession;
import io.execvori.runtime.spi.SessionRequest;
import io.execvori.runtime.stub.StubRuntime;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Shared, thread-safe application entry point for the M0 server and CLI. */
public final class DemoService {
    public DemoService() {
    }

    public List<RuntimeDescriptor> runtimes() {
        return List.of(StubRuntime.DESCRIPTOR);
    }

    /** Runs a local fixture. Caller owns any transport request-size policy. */
    public DemoResult run(String prompt) {
        RunRequest request = new RunRequest(UUID.randomUUID(), prompt);
        Project project = new Project(UUID.randomUUID(), "M0 demonstration",
                Path.of("").toAbsolutePath(), Instant.now());
        List<RuntimeEvent> events = new ArrayList<>();
        try (StubRuntime runtime = new StubRuntime();
             RuntimeSession session = runtime.openSession(new SessionRequest(project))) {
            Run run = session.execute(request, events::add, CancellationToken.NONE);
            return new DemoResult(runtime.descriptor().id(), run, events);
        }
    }
}
