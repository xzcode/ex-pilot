package io.execvori.control.engineering;

import static io.execvori.control.engineering.EngineeringProtocol.*;
import static org.junit.jupiter.api.Assertions.*;
import io.execvori.domain.Project;
import io.execvori.domain.RunState;
import io.execvori.runtime.spi.CancellationSource;
import io.execvori.runtime.spi.CancellationToken;
import io.execvori.runtime.spi.RunRequest;
import io.execvori.runtime.spi.RuntimeCheckpoint;
import io.execvori.runtime.spi.RuntimeCleanupException;
import io.execvori.runtime.spi.RuntimeJournal;
import io.execvori.runtime.spi.SessionRequest;
import java.lang.reflect.Proxy;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EngineeringRuntimeTest {
    @TempDir Path temporary;

    @Test void actualOrderedStagesRequireThreeApprovalsAndRetainObservedEvidence() throws Exception {
        Project project = repository(); Path marker = temporary.resolve("stages.txt");
        EngineeringCatalog catalog = pipeline(marker); Binding binding = binding(project, catalog); Journal journal = new Journal();
        AtomicInteger approvals = new AtomicInteger(); List<String> stages = List.of("BUILD", "TEST", "REVIEW");
        try (EngineeringRuntime runtime = new EngineeringRuntime(catalog, binding.store);
             var session = runtime.openSession(new SessionRequest(project))) {
            var result = session.execute(new RunRequest(binding.execution.runId(), "ignored model-free prompt"), event -> { }, CancellationToken.NONE,
                    (request, token) -> {
                        int index = approvals.getAndIncrement();
                        assertTrue(request.description().contains("Executable SHA-256")); assertTrue(request.description().contains("Exact argv"));
                        assertTrue(request.description().contains(stages.get(index)));
                        try { assertEquals(index, Files.exists(marker) ? Files.readAllLines(marker).size() : 0); }
                        catch (Exception failure) { throw new IllegalStateException(failure); }
                        return true;
                    }, journal);
            assertEquals(RunState.SUCCEEDED, result.state());
        }
        assertEquals(stages, Files.readAllLines(marker)); assertEquals(3, approvals.get()); assertNull(journal.pending);
        assertEquals(List.of("step-1-build", "step-2-test", "step-3-review"), journal.completed);
        Evidence evidence = binding.evidence.get(); assertNotNull(evidence);
        assertEquals(EngineeringCatalog.sha256(evidence.content()), evidence.sha256());
        assertTrue(evidence.content().contains("actual-stage=BUILD")); assertTrue(evidence.content().contains("actual-stage=REVIEW"));
        assertEquals(binding.execution.snapshot().sourceSha256(), evidence.sourceSha256());
        Execution successful = new Execution(binding.execution.id(), project.id(), binding.execution.sessionId(), binding.execution.runId(),
                "checks", "Observed successful fixture", Kind.PIPELINE, null, null, binding.execution.snapshot(), RunState.SUCCEEDED,
                ExecutionState.REVIEW_REQUIRED, evidence.sha256(), evidence.sourceSha256(), null, binding.execution.createdAt());
        catalog.validateEvidenceSource(successful);
        var original = catalog.profile("checks");
        EngineeringCatalog changedProfile = new EngineeringCatalog(true, Map.of("checks", new EngineeringCatalog.Profile(
                "Changed operator profile", Kind.PIPELINE, original.steps(), null, null)));
        assertThrows(IllegalArgumentException.class, () -> changedProfile.validateEvidenceSource(successful));
    }

    @Test void journalFailurePreventsEffectsAndCompletionFailurePreservesStartedIntent() throws Exception {
        Project project = repository(); Path marker = temporary.resolve("effects.txt"); EngineeringCatalog catalog = pipeline(marker);
        Binding noStart = binding(project, catalog); Journal beginFails = new Journal(); beginFails.failBegin = true;
        try (EngineeringRuntime runtime = new EngineeringRuntime(catalog, noStart.store);
             var session = runtime.openSession(new SessionRequest(project))) {
            var result = session.execute(new RunRequest(noStart.execution.runId(), "fixture plan"), event -> { }, CancellationToken.NONE, (a, c) -> true, beginFails);
            assertEquals(RunState.FAILED, result.state()); assertFalse(Files.exists(marker));
        }
        Binding uncertain = binding(project, catalog); Journal completeFails = new Journal(); completeFails.failComplete = true;
        List<io.execvori.runtime.spi.RuntimeEvent> observed = new ArrayList<>();
        RuntimeCleanupException completionFailure;
        try (EngineeringRuntime runtime = new EngineeringRuntime(catalog, uncertain.store);
             var session = runtime.openSession(new SessionRequest(project))) {
            completionFailure = assertThrows(RuntimeCleanupException.class, () -> session.execute(new RunRequest(uncertain.execution.runId(), "fixture plan"),
                    observed::add, CancellationToken.NONE, (a, c) -> true, completeFails));
        }
        String boundary = "Actual cleanup refusal: " + completionFailure.getMessage() + "; pending=" + completeFails.pending
                + "; completion checkpoint=" + completeFails.completionAttempt + "; committed runtime observations=" + observed;
        assertEquals("Engineering operation completion could not be committed; no automatic replay is allowed", completionFailure.getMessage(), boundary);
        assertEquals("step-1-build", completeFails.pending, boundary);
        assertNotNull(completeFails.completionAttempt, "The injected completion failure must be reached. " + boundary);
        assertTrue(completeFails.completionAttempt.content().contains("outcome=BUILD exit 0"), boundary);
        assertTrue(Files.exists(marker), "The actual successful command must precede the injected completion failure. " + boundary);
        assertEquals(List.of("BUILD"), Files.readAllLines(marker));
        assertNull(uncertain.evidence.get());
    }

    @Test void changedSourceAndChangedExecutableCannotConsumeTheirEarlierApproval() throws Exception {
        Project project = repository(); Path marker = temporary.resolve("effects.txt"); EngineeringCatalog catalog = pipeline(marker);
        Binding source = binding(project, catalog); Journal journal = new Journal();
        try (EngineeringRuntime runtime = new EngineeringRuntime(catalog, source.store);
             var session = runtime.openSession(new SessionRequest(project))) {
            var result = session.execute(new RunRequest(source.execution.runId(), "fixture plan"), event -> { }, CancellationToken.NONE, (a, c) -> {
                try { Files.writeString(project.workspace().resolve("source.txt"), "changed while approval was pending\n"); }
                catch (Exception failure) { throw new IllegalStateException(failure); }
                return true;
            }, journal);
            assertEquals(RunState.FAILED, result.state()); assertNull(journal.pending); assertFalse(Files.exists(marker));
        }
        Path executable = temporary.resolve("reviewed-executable.exe"); Files.writeString(executable, "original executable bytes");
        assertTrue(executable.toFile().setExecutable(true));
        List<EngineeringCatalog.Command> steps = List.of("BUILD", "TEST", "REVIEW").stream()
                .map(stage -> new EngineeringCatalog.Command(stage, List.of(executable.toString()), Set.of(), 5, 4096)).toList();
        EngineeringCatalog changed = new EngineeringCatalog(true, Map.of("checks", new EngineeringCatalog.Profile("Checks", Kind.PIPELINE, steps, null, null)));
        Binding binary = binding(project, changed); Journal binaryJournal = new Journal();
        try (EngineeringRuntime runtime = new EngineeringRuntime(changed, binary.store);
             var session = runtime.openSession(new SessionRequest(project))) {
            var result = session.execute(new RunRequest(binary.execution.runId(), "fixture plan"), event -> { }, CancellationToken.NONE, (a, c) -> {
                try { Files.writeString(executable, "different executable bytes"); } catch (Exception failure) { throw new IllegalStateException(failure); }
                return true;
            }, binaryJournal);
            assertEquals(RunState.FAILED, result.state()); assertNull(binaryJournal.pending);
        }
    }

    @Test void directCommandsBoundTimeoutOutputAndStopTheirObservedChild() throws Exception {
        AtomicReference<Long> root = new AtomicReference<>();
        assertThrows(IllegalArgumentException.class, () -> EngineeringProcessRunner.run(command("wait"), temporary,
                EngineeringCatalog.commandEnvironment(Set.of()), Duration.ofMillis(150), 4096, CancellationToken.NONE, root::set));
        assertFalse(ProcessHandle.of(root.get()).map(ProcessHandle::isAlive).orElse(false));
        try {
            var result = EngineeringProcessRunner.run(command("flood"), temporary, EngineeringCatalog.commandEnvironment(Set.of()),
                    Duration.ofSeconds(5), 1024, CancellationToken.NONE, pid -> { });
            assertTrue(result.truncated()); assertTrue(result.output().length() <= 1024);
        } catch (IllegalArgumentException bounded) { assertTrue(bounded.getMessage().contains("output limit")); }
        CancellationSource cancellation = new CancellationSource(); Path childPid = temporary.resolve("child.pid"); CountDownLatch started = new CountDownLatch(1);
        List<String> childCommand = command("child", childPid.toString());
        CompletableFuture<?> result = CompletableFuture.runAsync(() -> EngineeringProcessRunner.run(childCommand, temporary,
                EngineeringCatalog.commandEnvironment(Set.of()), Duration.ofSeconds(15), 4096, cancellation, pid -> { root.set(pid); started.countDown(); }));
        assertTrue(started.await(5, TimeUnit.SECONDS));
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        Path childReady = childPid.resolveSibling(childPid.getFileName() + ".ready");
        while (!Files.exists(childReady) && System.nanoTime() < deadline) Thread.sleep(10);
        assertTrue(Files.exists(childReady)); long child = Long.parseLong(Files.readString(childPid));
        // The fixture stays alive while its child is sampled; no exited parent PID is used for ownership.
        Thread.sleep(80); cancellation.cancel();
        assertThrows(java.util.concurrent.ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS));
        assertFalse(ProcessHandle.of(root.get()).map(ProcessHandle::isAlive).orElse(false));
        assertFalse(ProcessHandle.of(child).map(ProcessHandle::isAlive).orElse(false));

        String executable = command("wait").getFirst();
        String classpath = java.util.stream.Stream.of(EngineeringPinnedProcessFixture.class, EngineeringCatalog.class, CancellationToken.class, Project.class)
                .map(type -> { try { return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(); }
                    catch (Exception failure) { throw new IllegalStateException(failure); } }).distinct()
                .collect(java.util.stream.Collectors.joining(java.io.File.pathSeparator));
        Path pinnedOutput = temporary.resolve("pinned-process.log");
        Process pinned = new ProcessBuilder(executable, "-Djdk.virtualThreadScheduler.parallelism=1", "-Djdk.virtualThreadScheduler.maxPoolSize=1",
                "-cp", classpath, EngineeringPinnedProcessFixture.class.getName(), temporary.toString(), executable)
                .redirectErrorStream(true).redirectOutput(pinnedOutput.toFile()).start();
        try {
            assertTrue(pinned.waitFor(20, TimeUnit.SECONDS), "Single-carrier process cleanup must stay bounded");
            assertEquals(0, pinned.exitValue(), Files.readString(pinnedOutput));
            assertTrue(Files.readString(pinnedOutput).contains("single-carrier command output and cleanup confirmed"));
        } finally { if (pinned.isAlive()) pinned.destroyForcibly(); }
    }

    @Test void oneWirePostHashesAnEchoedBodyAndNeverFollowsRedirectsOrRetriesAResponseLoss() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1"))) {
            AtomicInteger requests = new AtomicInteger(); AtomicReference<String> received = new AtomicReference<>();
            Thread peer = Thread.ofVirtual().start(() -> {
                try (var socket = server.accept()) {
                    requests.incrementAndGet(); received.set(readRequest(socket.getInputStream()));
                    socket.getOutputStream().write("HTTP/1.1 202 Accepted\r\nContent-Length: 20\r\nConnection: close\r\n\r\nsecret-echoed-token!".getBytes(StandardCharsets.US_ASCII));
                } catch (Exception failed) { throw new IllegalStateException(failed); }
            });
            var result = EngineeringHttp.send(http(server.getLocalPort()), "{\"actual\":true}", CancellationToken.NONE);
            peer.join(Duration.ofSeconds(2)); assertEquals(1, requests.get()); assertEquals(202, result.status());
            assertEquals(20, result.responseBytes()); assertFalse(result.summary().contains("secret-echoed-token!"));
            assertTrue(received.get().contains("POST /integration HTTP/1.1")); assertTrue(received.get().endsWith("{\"actual\":true}"));
        }
        for (boolean redirect : List.of(false, true)) {
            try (ServerSocket server = new ServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1"))) {
                AtomicInteger requests = new AtomicInteger(); server.setSoTimeout(700);
                Thread peer = Thread.ofVirtual().start(() -> {
                    try {
                        try (var socket = server.accept()) {
                            requests.incrementAndGet(); readRequest(socket.getInputStream());
                            if (redirect) socket.getOutputStream().write(("HTTP/1.1 307 Redirect\r\nContent-Length: 0\r\nLocation: http://127.0.0.1:"
                                    + server.getLocalPort() + "/again\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                        }
                        try (var repeated = server.accept()) { requests.incrementAndGet(); }
                    } catch (java.net.SocketTimeoutException expected) { }
                    catch (Exception failed) { throw new IllegalStateException(failed); }
                });
                if (redirect) assertEquals(307, EngineeringHttp.send(http(server.getLocalPort()), "{}", CancellationToken.NONE).status());
                else assertThrows(IllegalArgumentException.class, () -> EngineeringHttp.send(http(server.getLocalPort()), "{}", CancellationToken.NONE));
                peer.join(Duration.ofSeconds(2)); assertFalse(peer.isAlive()); assertEquals(1, requests.get());
            }
        }
    }

    @Test void exactIndexCommitAndExactShaPushUseActualLocalGitObjects() throws Exception {
        Project project = repository(); String git = gitExecutable();
        Files.createDirectories(project.workspace().resolve("nested"));
        Files.writeString(project.workspace().resolve("nested/second.txt"), "new staged file\n");
        Files.writeString(project.workspace().resolve("source.txt"), "staged change\n"); git(project.workspace(), "add", "source.txt", "nested/second.txt");
        EngineeringGit.Source before = EngineeringGit.source(project.workspace(), git);
        for (Kind kind : List.of(Kind.GIT_PUSH, Kind.CI, Kind.DEPLOY))
            assertThrows(IllegalArgumentException.class, () -> EngineeringGit.requireSourceMatchesAction(project.workspace(), git, kind));
        Files.writeString(project.workspace().resolve("source.txt"), "unstaged source differs from index\n");
        assertThrows(IllegalArgumentException.class, () -> EngineeringGit.requireSourceMatchesAction(project.workspace(), git, Kind.GIT_COMMIT));
        Files.writeString(project.workspace().resolve("source.txt"), "staged change\n");
        Path untracked = project.workspace().resolve("not-staged.txt"); Files.writeString(untracked, "untracked source input\n");
        assertThrows(IllegalArgumentException.class, () -> EngineeringGit.requireSourceMatchesAction(project.workspace(), git, Kind.GIT_COMMIT));
        Files.delete(untracked);
        EngineeringCatalog stagedCatalog = pipeline(temporary.resolve("unused-stages.txt"));
        PlanSnapshot stagedPlan = stagedCatalog.snapshot(project, "checks", null);
        git(project.workspace(), "reset", "HEAD", "--", "nested/second.txt");
        assertThrows(IllegalArgumentException.class, () -> stagedCatalog.validate(stagedPlan));
        git(project.workspace(), "add", "nested/second.txt");
        EngineeringGit.validateMutation(project.workspace(), git, Kind.GIT_COMMIT);
        var committed = EngineeringProcessRunner.run(EngineeringGit.commitArgv(git, "exact approved tree"), project.workspace(), EngineeringGit.environment(),
                Duration.ofSeconds(10), 4096, CancellationToken.NONE, pid -> { });
        assertEquals(0, committed.exitCode());
        String head = EngineeringGit.verifyCommit(project.workspace(), git, before.head(), before.indexSha256());
        assertNotEquals(before.head(), head);
        assertThrows(IllegalArgumentException.class, () -> stagedCatalog.validate(stagedPlan));
        for (Kind kind : List.of(Kind.GIT_PUSH, Kind.CI, Kind.DEPLOY))
            EngineeringGit.requireSourceMatchesAction(project.workspace(), git, kind);
        Path bare = temporary.resolve("remote.git"); git(temporary, "init", "--bare", "--quiet", "--template=", bare.toString());
        EngineeringGit.validateMutation(project.workspace(), git, Kind.GIT_PUSH);
        var pushed = EngineeringProcessRunner.run(EngineeringGit.pushArgv(git, bare.toString(), head, "refs/heads/accepted"), project.workspace(), EngineeringGit.environment(),
                Duration.ofSeconds(10), 4096, CancellationToken.NONE, pid -> { });
        assertEquals(0, pushed.exitCode(), pushed.output());
        assertEquals(head, git(temporary, "--git-dir", bare.toString(), "rev-parse", "refs/heads/accepted").strip());
    }

    @Test void chunkedResponsesHaveBoundedFramingAndUnicodeTargetsAreSentExactlyAsEncoded() throws Exception {
        for (int variant = 0; variant < 3; variant++) {
            final int selected = variant;
            try (ServerSocket server = new ServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1"))) {
                AtomicReference<String> request = new AtomicReference<>();
                Thread peer = Thread.ofVirtual().start(() -> {
                    try (var socket = server.accept()) {
                        request.set(readRequest(socket.getInputStream()));
                        String response = switch (selected) {
                            case 0 -> "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n3\r\nfoo\r\n3\r\nbar\r\n0\r\nX-Receipt: private\r\n\r\n";
                            case 1 -> "HTTP/1.1 200 OK\r\nContent-Length: 4097\r\nConnection: close\r\n\r\n";
                            default -> "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nContent-Length: 0\r\nConnection: close\r\n\r\n0\r\n\r\n";
                        };
                        socket.getOutputStream().write(response.getBytes(StandardCharsets.US_ASCII));
                    } catch (Exception failure) { throw new IllegalStateException(failure); }
                });
                var profile = new EngineeringCatalog.Http(URI.create("http://127.0.0.1:" + server.getLocalPort() + "/检查"),
                        "{\"source\":\"${sourceCommit}\",\"evidence\":\"${evidenceSha256}\"}", "", true, 5, 4096);
                if (selected == 0) {
                    var result = EngineeringHttp.send(profile, "{}", CancellationToken.NONE);
                    assertEquals(6, result.responseBytes()); assertEquals(EngineeringCatalog.sha256("foobar"), result.responseSha256());
                    assertFalse(result.summary().contains("private"));
                } else assertThrows(IllegalArgumentException.class, () -> EngineeringHttp.send(profile, "{}", CancellationToken.NONE));
                peer.join(Duration.ofSeconds(2)); assertFalse(peer.isAlive());
                assertTrue(request.get().startsWith("POST /%E6%A3%80%E6%9F%A5 HTTP/1.1"));
            }
        }
    }

    @Test void actualHttpsUsesDefaultTrustAndRejectsAnUntrustedCertificateOrWrongHostnameBeforePost() throws Exception {
        Path matching = tlsIdentity("matching", "ip:127.0.0.1");
        tlsExchange(matching, true, true);
        tlsExchange(matching, false, false);
        Path wrongHostname = tlsIdentity("wrong-host", "dns:fixture.invalid");
        tlsExchange(wrongHostname, true, false);
    }

    private Path tlsIdentity(String name, String san) throws Exception {
        String binary = System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
        Path store = temporary.resolve(name + ".p12"), output = temporary.resolve(name + "-keytool.log");
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", binary).toString(),
                "-genkeypair", "-alias", "integration", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2",
                "-dname", "CN=fixture.invalid", "-ext", "SAN=" + san, "-storetype", "PKCS12", "-keystore", store.toString(),
                "-storepass", "fixture-only-password", "-noprompt").redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try { assertTrue(process.waitFor(30, TimeUnit.SECONDS)); assertEquals(0, process.exitValue(), Files.readString(output)); }
        finally { if (process.isAlive()) process.destroyForcibly(); }
        return store;
    }

    private void tlsExchange(Path keyStorePath, boolean explicitlyTrustedInFixtureJvm, boolean expectedSuccess) throws Exception {
        java.security.KeyStore keyStore = java.security.KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(keyStorePath)) { keyStore.load(input, "fixture-only-password".toCharArray()); }
        var keys = javax.net.ssl.KeyManagerFactory.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm());
        keys.init(keyStore, "fixture-only-password".toCharArray()); var tls = javax.net.ssl.SSLContext.getInstance("TLS");
        tls.init(keys.getKeyManagers(), null, null);
        try (var server = (javax.net.ssl.SSLServerSocket) tls.getServerSocketFactory().createServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1"))) {
            server.setSoTimeout(10000); AtomicInteger connections = new AtomicInteger(), requests = new AtomicInteger();
            AtomicReference<Exception> tlsFailure = new AtomicReference<>();
            Thread peer = Thread.ofVirtual().start(() -> {
                try (var socket = (javax.net.ssl.SSLSocket) server.accept()) {
                    connections.incrementAndGet(); socket.setSoTimeout(8000); socket.startHandshake();
                    readRequest(socket.getInputStream()); requests.incrementAndGet();
                    socket.getOutputStream().write("HTTP/1.1 202 Accepted\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                } catch (Exception failure) { tlsFailure.set(failure); }
            });
            String binary = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
            List<String> argv = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", binary).toString()));
            if (explicitlyTrustedInFixtureJvm) argv.addAll(List.of("-Djavax.net.ssl.trustStore=" + keyStorePath,
                    "-Djavax.net.ssl.trustStorePassword=fixture-only-password", "-Djavax.net.ssl.trustStoreType=PKCS12"));
            String classpath = java.util.stream.Stream.of(EngineeringHttpsFixture.class, EngineeringCatalog.class, CancellationToken.class, Project.class)
                    .map(type -> { try { return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(); }
                        catch (Exception failure) { throw new IllegalStateException(failure); } }).distinct()
                    .collect(java.util.stream.Collectors.joining(java.io.File.pathSeparator));
            argv.addAll(List.of("-cp", classpath, EngineeringHttpsFixture.class.getName(), "https://127.0.0.1:" + server.getLocalPort() + "/integration"));
            Path output = temporary.resolve("tls-client-" + UUID.randomUUID() + ".log");
            ProcessBuilder builder = new ProcessBuilder(argv).redirectErrorStream(true).redirectOutput(output.toFile());
            builder.environment().put("EX_ENGINEERING_TLS_FIXTURE_TOKEN", UUID.randomUUID().toString());
            Process process = builder.start();
            try {
                assertTrue(process.waitFor(15, TimeUnit.SECONDS));
                assertEquals(expectedSuccess ? 0 : 2, process.exitValue(), Files.readString(output));
            } finally { if (process.isAlive()) process.destroyForcibly(); }
            peer.join(Duration.ofSeconds(10)); assertFalse(peer.isAlive()); assertEquals(1, connections.get());
            assertEquals(expectedSuccess ? 1 : 0, requests.get());
            if (expectedSuccess) assertNull(tlsFailure.get());
            else assertInstanceOf(javax.net.ssl.SSLException.class, tlsFailure.get(), "TLS identity/trust refusal must occur before any HTTP request");
        }
    }

    private EngineeringCatalog pipeline(Path marker) throws Exception {
        List<EngineeringCatalog.Command> steps = new ArrayList<>();
        for (String stage : List.of("BUILD", "TEST", "REVIEW")) steps.add(new EngineeringCatalog.Command(stage,
                command("write", marker.toString(), stage), Set.of(), 10, 4096));
        return new EngineeringCatalog(true, Map.of("checks", new EngineeringCatalog.Profile("Actual controlled checks", Kind.PIPELINE, steps, null, null)));
    }
    private Binding binding(Project project, EngineeringCatalog catalog) {
        PlanSnapshot snapshot = catalog.snapshot(project, "checks", null); UUID id = UUID.randomUUID();
        Execution execution = new Execution(id, project.id(), UUID.randomUUID(), UUID.randomUUID(), "checks", "Actual controlled execution", Kind.PIPELINE,
                null, null, snapshot, RunState.RUNNING, ExecutionState.RUNNING, null, null, null, Instant.now());
        return new Binding(execution);
    }
    private static final class Binding {
        final Execution execution; final AtomicReference<Evidence> evidence = new AtomicReference<>(); final EngineeringStore store;
        Binding(Execution execution) {
            this.execution = execution;
            store = (EngineeringStore) Proxy.newProxyInstance(EngineeringStore.class.getClassLoader(), new Class<?>[]{EngineeringStore.class}, (proxy, method, args) -> {
                return switch (method.getName()) {
                    case "findExecutionForRun" -> execution.runId().equals(args[0]) ? Optional.of(execution) : Optional.empty();
                    case "findExecution" -> execution.id().equals(args[0]) ? Optional.of(execution) : Optional.empty();
                    case "saveEngineeringEvidence" -> { evidence.set((Evidence) args[0]); yield args[0]; }
                    default -> throw new UnsupportedOperationException(method.getName());
                };
            });
        }
    }
    private static final class Journal implements RuntimeJournal {
        String pending; boolean saved, failBegin, failComplete; final List<String> completed = new ArrayList<>();
        RuntimeCheckpoint completionAttempt;
        @Override public void save(RuntimeCheckpoint checkpoint) { assertNull(pending); saved = true; }
        @Override public void begin(String id, String kind, String description) {
            if (failBegin) throw new IllegalStateException("controlled begin persistence failure");
            assertTrue(saved); assertNull(pending); assertFalse(completed.contains(id)); pending = id;
        }
        @Override public void complete(String id, RuntimeCheckpoint checkpoint) {
            completionAttempt = checkpoint;
            if (failComplete) throw new IllegalStateException("controlled completion persistence failure");
            assertEquals(id, pending); completed.add(id); pending = null;
        }
    }
    private Project repository() throws Exception {
        Path root = temporary.resolve("source-" + UUID.randomUUID()); Files.createDirectory(root);
        git(root, "init", "--quiet", "--template="); git(root, "config", "user.name", "Engineering Fixture");
        git(root, "config", "user.email", "fixture@example.invalid"); git(root, "config", "commit.gpgsign", "false");
        git(root, "config", "push.gpgsign", "false"); git(root, "config", "core.autocrlf", "false");
        Files.writeString(root.resolve("source.txt"), "baseline\n"); git(root, "add", "source.txt"); git(root, "commit", "--quiet", "-m", "baseline");
        return new Project(UUID.randomUUID(), "Engineering fixture", root.toRealPath(), Instant.now());
    }
    private static List<String> command(String... values) throws Exception {
        String binary = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        List<String> argv = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", binary).toString(), "-cp",
                Path.of(EngineeringCommandFixture.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(), EngineeringCommandFixture.class.getName()));
        argv.addAll(List.of(values)); return argv;
    }
    private static String gitExecutable() {
        String name = System.getProperty("os.name").startsWith("Windows") ? "git.exe" : "git";
        for (String directory : System.getenv("PATH").split(java.util.regex.Pattern.quote(java.io.File.pathSeparator))) {
            if (directory.isBlank()) continue; Path path = Path.of(directory).resolve(name).toAbsolutePath();
            if (Files.isRegularFile(path) && Files.isExecutable(path)) return path.toString();
        }
        throw new IllegalStateException("Git is required by the engineering fixture");
    }
    private static String git(Path root, String... arguments) throws Exception {
        List<String> argv = new ArrayList<>(List.of(gitExecutable())); argv.addAll(List.of(arguments));
        Process process = new ProcessBuilder(argv).directory(root.toFile()).redirectErrorStream(true).start();
        byte[] output = process.getInputStream().readAllBytes(); assertTrue(process.waitFor(10, TimeUnit.SECONDS));
        assertEquals(0, process.exitValue(), new String(output, StandardCharsets.UTF_8)); return new String(output, StandardCharsets.UTF_8);
    }
    private static EngineeringCatalog.Http http(int port) {
        return new EngineeringCatalog.Http(URI.create("http://127.0.0.1:" + port + "/integration"),
                "{\"source\":\"${sourceCommit}\",\"evidence\":\"${evidenceSha256}\"}", "", true, 5, 4096);
    }
    private static String readRequest(java.io.InputStream input) throws Exception {
        var head = new java.io.ByteArrayOutputStream(); String headers;
        do { int next = input.read(); if (next == -1) throw new java.io.EOFException(); head.write(next); headers = head.toString(StandardCharsets.US_ASCII); }
        while (!headers.endsWith("\r\n\r\n"));
        int length = 0; for (String line : headers.split("\r\n")) if (line.startsWith("Content-Length: ")) length = Integer.parseInt(line.substring(16));
        return headers + new String(input.readNBytes(length), StandardCharsets.UTF_8);
    }
}
