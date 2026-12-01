package io.execvori.server.worker;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Runs ownership probes in isolated real JVMs so tests never rewrite the user's ownership registry. */
@Timeout(45)
class HostWorkspaceOwnershipTest {
    @TempDir Path temporary;
    private static final UUID LEASE = UUID.fromString("56ce07bc-784d-4f75-a030-4da1e2f8c834");

    @Test void oneJvmRejectsSameAndOverlappingRootsButAllowsDisjointScopes() throws Exception {
        run("same-jvm");
    }

    @Test void closingAnUnresolvedLeaseRetainsOwnershipUntilOriginalStateReconciles() throws Exception {
        run("retained");
    }

    @Test void actualProcessesRetainUncertainWorkspaceOwnershipAfterOwnerDies() throws Exception {
        Child holder = start("hold");
        try {
            awaitOutput(holder, "READY");
            // No active lease is recorded yet: this refusal proves the OS lock remains held.
            run("probe-blocked");
            holder.process().getOutputStream().write('B');
            holder.process().getOutputStream().flush();
            awaitOutput(holder, "ACTIVE");
            holder.process().destroyForcibly();
            assertTrue(holder.process().waitFor(8, TimeUnit.SECONDS), "The owned fixture JVM must terminate");
            // No process owns the OS lock now. The durable active lease must still block a new state directory.
            run("probe-blocked");
            run("recover-original");
            run("probe-free");
        } finally {
            if (holder.process().isAlive()) {
                holder.process().destroyForcibly();
                holder.process().waitFor(8, TimeUnit.SECONDS);
            }
        }
    }

    private static void awaitOutput(Child child, String expected) throws Exception {
        long until = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (child.process().isAlive() && System.nanoTime() < until
                && !Files.readString(child.log()).contains(expected)) Thread.sleep(25);
        assertTrue(child.process().isAlive(), () -> read(child.log()));
        assertTrue(Files.readString(child.log()).contains(expected), () -> read(child.log()));
    }

    private void run(String mode) throws Exception {
        Child child = start(mode);
        try {
            assertTrue(child.process().waitFor(20, TimeUnit.SECONDS), () -> "Ownership fixture timed out: " + read(child.log()));
            assertEquals(0, child.process().exitValue(), () -> read(child.log()));
            assertTrue(Files.readString(child.log()).contains("OK " + mode), () -> read(child.log()));
        } finally {
            if (child.process().isAlive()) {
                child.process().destroyForcibly();
                child.process().waitFor(8, TimeUnit.SECONDS);
            }
        }
    }

    private Child start(String mode) throws IOException {
        Path base = temporary.toRealPath();
        Path simulatedUser = Files.createDirectories(base.resolve("isolated-user"));
        String executable = System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("win") ? "java.exe" : "java";
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Path output = base.resolve(mode + "-" + UUID.randomUUID() + ".log");
        Files.createFile(output);
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", executable).toString(),
                "-Duser.home=" + simulatedUser, "-cp", classpath, Probe.class.getName(), mode, base.toString())
                .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        return new Child(process, output);
    }

    private record Child(Process process, Path log) { }
    private static String read(Path log) {
        try { return Files.readString(log); }
        catch (IOException failure) { return "Ownership fixture output is unavailable"; }
    }

    /** Public entry point only for child JVM fixtures; no network, models, or uncontrolled subprocesses. */
    public static final class Probe {
        public static void main(String[] args) throws Exception {
            String mode = args[0];
            Path base = Path.of(args[1]).toRealPath();
            Path parent = Files.createDirectories(base.resolve("workspace-container"));
            Path scope = Files.createDirectories(parent.resolve("checkout"));
            Path nested = Files.createDirectories(scope.resolve("nested"));
            Path separate = Files.createDirectories(base.resolve("separate-checkout"));
            Path first = Files.createDirectories(base.resolve("state-one"));
            Path second = Files.createDirectories(base.resolve("state-two"));
            Path third = Files.createDirectories(base.resolve("state-three"));
            switch (mode) {
                case "same-jvm" -> {
                    try (var owner = HostWorkspaceOwnership.acquire(first, List.of(scope))) {
                        refused(() -> HostWorkspaceOwnership.acquire(second, List.of(scope)));
                        refused(() -> HostWorkspaceOwnership.acquire(second, List.of(nested)));
                        refused(() -> HostWorkspaceOwnership.acquire(second, List.of(parent)));
                        refused(() -> HostWorkspaceOwnership.acquire(first, List.of(scope)));
                        try (var independent = HostWorkspaceOwnership.acquire(third, List.of(separate))) {
                            UUID distinctLease = UUID.randomUUID();
                            independent.begin(distinctLease);
                            independent.stopped(distinctLease);
                        }
                        owner.begin(LEASE);
                        owner.stopped(LEASE);
                    }
                    try (var next = HostWorkspaceOwnership.acquire(second, List.of(scope))) {
                        next.begin(LEASE);
                        next.stopped(LEASE);
                    }
                }
                case "retained" -> {
                    try (var owner = HostWorkspaceOwnership.acquire(first, List.of(scope))) { owner.begin(LEASE); }
                    refused(() -> HostWorkspaceOwnership.acquire(second, List.of(scope)));
                    try (var recovered = HostWorkspaceOwnership.acquire(first, List.of(scope))) {
                        expectIo(() -> { recovered.begin(UUID.randomUUID()); return null; });
                        expectIo(() -> { recovered.stopped(UUID.randomUUID()); return null; });
                        recovered.stopped(LEASE);
                        recovered.stopped(LEASE); // An already committed stopped receipt is idempotent.
                    }
                    try (var next = HostWorkspaceOwnership.acquire(second, List.of(scope))) {
                        UUID lease = UUID.randomUUID(); next.begin(lease); next.stopped(lease);
                    }
                }
                case "hold" -> {
                    try (var owner = HostWorkspaceOwnership.acquire(first, List.of(scope))) {
                        // A failed same-JVM acquisition must not close a descriptor for the owner's lock inode.
                        refused(() -> HostWorkspaceOwnership.acquire(second, List.of(scope)));
                        System.out.println("READY"); System.out.flush();
                        if (System.in.read() != 'B') throw new AssertionError("Missing fixture lease-start command");
                        owner.begin(LEASE);
                        System.out.println("ACTIVE"); System.out.flush();
                        System.in.read();
                    }
                }
                case "probe-blocked" -> refused(() -> HostWorkspaceOwnership.acquire(second, List.of(scope)));
                case "recover-original" -> {
                    try (var original = HostWorkspaceOwnership.acquire(first, List.of(scope))) { original.stopped(LEASE); }
                }
                case "probe-free" -> {
                    try (var available = HostWorkspaceOwnership.acquire(second, List.of(scope))) {
                        available.begin(LEASE); available.stopped(LEASE);
                    }
                }
                default -> throw new IllegalArgumentException("Unknown ownership fixture");
            }
            System.out.println("OK " + mode);
        }

        private static void refused(Callable<HostWorkspaceOwnership> action) throws Exception {
            HostWorkspaceOwnership unexpected;
            try { unexpected = action.call(); }
            catch (IOException expected) { return; }
            unexpected.close();
            throw new AssertionError("An overlapping or retained workspace was incorrectly admitted");
        }
        private static void expectIo(Callable<Void> action) throws Exception {
            try { action.call(); }
            catch (IOException expected) { return; }
            throw new AssertionError("An unresolved lease was incorrectly replaced or cleared");
        }
    }
}
