package io.execvori.control.engineering;

import io.execvori.runtime.spi.CancellationToken;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Isolated JVM with one virtual carrier; an actual command runs while its virtual caller holds a monitor. */
public final class EngineeringPinnedProcessFixture {
    public static void main(String[] arguments) throws Exception {
        CompletableFuture<EngineeringProcessRunner.Result> outcome = new CompletableFuture<>();
        Object gate = new Object();
        Thread caller = Thread.ofVirtual().start(() -> {
            synchronized (gate) {
                try {
                    outcome.complete(EngineeringProcessRunner.run(List.of(arguments[1], "-version"), Path.of(arguments[0]),
                            EngineeringCatalog.commandEnvironment(Set.of()), Duration.ofSeconds(10), 4096,
                            CancellationToken.NONE, pid -> { }));
                } catch (Throwable failure) { outcome.completeExceptionally(failure); }
            }
        });
        EngineeringProcessRunner.Result result = outcome.get(15, TimeUnit.SECONDS);
        if (!caller.join(Duration.ofSeconds(2)) || result.exitCode() != 0 || result.truncated() || !result.output().contains("version"))
            throw new IllegalStateException("Actual pinned-caller process output and cleanup were not confirmed");
        System.out.println("single-carrier command output and cleanup confirmed");
    }
}
