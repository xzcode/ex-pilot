package io.execvori.server.worker;

import static io.execvori.control.remote.RemoteProtocol.*;
import com.fasterxml.jackson.databind.JsonNode;
import io.execvori.control.ExecutionService;
import io.execvori.control.remote.RemoteCoordinator;
import io.execvori.control.store.IdempotencyRequest;
import io.execvori.domain.ApprovalStatus;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.Project;
import io.execvori.domain.RunState;
import io.execvori.domain.Session;
import io.execvori.runtime.nativeapi.NativeRuntime;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.RuntimeApproval;
import io.execvori.runtime.spi.RuntimeEvent;
import io.execvori.runtime.stub.StubRuntime;
import io.execvori.storage.RemoteFrameCodec;
import io.execvori.storage.SqliteExecutionStore;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Separate, outbound-only Worker process. It exposes no HTTP or browser management listener. */
public final class RemoteWorkerMain {
    private RemoteWorkerMain() { }

    public static void main(String[] args) {
        try {
            Map<String, String> options = new LinkedHashMap<>();
            String action = "run";
            int index = 0;
            if (args.length > 0 && !args[0].startsWith("--")) action = args[index++];
            while (index < args.length) {
                String key = args[index++];
                if (!List.of("--config", "--lease", "--confirm-stopped").contains(key) || options.containsKey(key)) {
                    throw new IllegalArgumentException("Use worker [run|inspect|reconcile] --config FILE [--lease UUID --confirm-stopped]");
                }
                String value = key.equals("--confirm-stopped") ? "true" : index < args.length ? args[index++] : null;
                if (value == null) throw new IllegalArgumentException("Missing Worker argument value");
                options.put(key, value);
            }
            if (!options.containsKey("--config") || !List.of("run", "inspect", "reconcile").contains(action)
                    || (!action.equals("reconcile") && options.size() != 1)
                    || (action.equals("reconcile") && (!options.containsKey("--lease") || !options.containsKey("--confirm-stopped")))) {
                throw new IllegalArgumentException("Use worker [run|inspect|reconcile] --config FILE [--lease UUID --confirm-stopped]");
            }
            RemoteWorkerConfig config = RemoteWorkerConfig.read(Path.of(options.get("--config")));
            try (WorkerProcess worker = new WorkerProcess(config)) {
                if (action.equals("inspect")) worker.inspect();
                else if (action.equals("reconcile")) worker.reconcile(UUID.fromString(options.get("--lease")));
                else {
                    Thread hook = new Thread(worker::close, "execvori-worker-shutdown");
                    Runtime.getRuntime().addShutdownHook(hook);
                    try { worker.run(); }
                    finally {
                        try { Runtime.getRuntime().removeShutdownHook(hook); }
                        catch (IllegalStateException shuttingDown) { /* JVM shutdown already owns the hook. */ }
                    }
                }
            }
        } catch (Exception failure) {
            // Runtime/provider errors, configuration contents and request bodies can contain private data.
            String status = failure instanceof RemoteWorkerHttp.Refused refused ? " (HTTP " + refused.status() + ")" : "";
            System.err.println("Worker stopped: " + failure.getClass().getSimpleName() + status
                    + ". Inspect the configured private state and connection settings; no task is automatically replayed.");
            System.exit(1);
        }
    }

    private record Identity(String credential, UUID workerId) {
        @Override public String toString() { return "WorkerIdentity[credential=redacted]"; }
    }

    /** The immutable lease, cursor and one unacknowledged frame survive a lost response. */
    private record Journal(Lease lease, UUID localRunId, long cursor, long nextSequence,
            String pendingFrame, long pendingCursor, Map<String, Long> approvalFrames, boolean completed) {
        Journal { approvalFrames = Map.copyOf(approvalFrames); }
        Journal withRun(UUID id) { return new Journal(lease, id, cursor, nextSequence, pendingFrame, pendingCursor, approvalFrames, completed); }
        Journal advanced(long after) { return new Journal(lease, localRunId, after, nextSequence, null, 0, approvalFrames, completed); }
        Journal pending(Frame frame, long after, RemoteFrameCodec codec) {
            Map<String, Long> approvals = new LinkedHashMap<>(approvalFrames);
            if (frame.kind() == FrameKind.APPROVAL) approvals.put(frame.approval().providerRequestId(), frame.sequence());
            return new Journal(lease, localRunId, cursor, nextSequence, codec.encode(frame), after, approvals, completed);
        }
        Journal acknowledged(Frame frame) {
            return new Journal(lease, localRunId, pendingCursor, nextSequence + 1, null, 0, approvalFrames,
                    frame.kind() == FrameKind.FINISHED || frame.kind() == FrameKind.UNCERTAIN);
        }
        Journal reconciled() { return new Journal(lease, localRunId, cursor, nextSequence, pendingFrame, pendingCursor, approvalFrames, true); }
    }

    private static final class WorkerProcess implements AutoCloseable {
        private final RemoteWorkerConfig config;
        private final Path directory;
        private final Path journals;
        private final UUID bootId = UUID.randomUUID();
        private final RemoteFrameCodec codec = new RemoteFrameCodec();
        private final AtomicBoolean closing = new AtomicBoolean();
        private final AtomicBoolean leaseExpired = new AtomicBoolean();
        private final Object startGate = new Object();
        private FileChannel ownershipChannel;
        private FileLock ownership;
        private HostWorkspaceOwnership hostOwnership;
        private SqliteExecutionStore store;
        private ExecutionService executions;
        private RemoteWorkerHttp http;
        private ScheduledExecutorService watchdog;
        private Identity identity;
        private volatile Journal current;
        private volatile long deadline = Long.MAX_VALUE;
        private long nextHeartbeat;
        private boolean connectionWarning;

        WorkerProcess(RemoteWorkerConfig config) throws Exception {
            this.config = config;
            directory = PrivateWorkerFiles.directory(config.stateDirectory());
            journals = PrivateWorkerFiles.directory(directory.resolve("leases"));
            try {
                Path lockFile = directory.resolve("worker.lock");
                if (Files.exists(lockFile, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(lockFile, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Worker ownership file must not be linked");
                }
                ownershipChannel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                PrivateWorkerFiles.restrict(lockFile, false);
                ownership = ownershipChannel.tryLock();
                if (ownership == null) throw new IOException("Another Worker process owns this state directory");
                Path manifest = directory.resolve("workspaces.json");
                Map<String, Object> manifestValue = new TreeMap<>();
                for (var workspace : config.workspaces().values()) {
                    workspace.verify();
                    manifestValue.put(workspace.id(), Map.of("path", workspace.path().toString(), "fileKey", workspace.fileKey(), "runtimes", workspace.runtimes()));
                }
                JsonNode manifestJson = RemoteWorkerConfig.JSON.valueToTree(Map.of("workspaces", manifestValue,
                        "controller", config.controller().toString(), "serverCertificateSha256", config.serverCertificateSha256(),
                        "allowLoopbackHttp", config.allowLoopbackHttp()));
                if (Files.exists(manifest)) {
                    if (!manifestJson.equals(RemoteWorkerConfig.JSON.readTree(PrivateWorkerFiles.readBounded(manifest, 65_536)))) {
                        throw new IOException("Worker workspace configuration changed; inspect old execution before using a new enrollment/state directory");
                    }
                } else PrivateWorkerFiles.write(manifest, RemoteWorkerConfig.JSON.writeValueAsBytes(manifestJson));
                hostOwnership = HostWorkspaceOwnership.acquire(directory,
                        config.workspaces().values().stream().map(RemoteWorkerConfig.WorkspaceConfig::path).toList());
                Path identityFile = directory.resolve("identity.json");
                if (Files.exists(identityFile, LinkOption.NOFOLLOW_LINKS)) {
                    identity = RemoteWorkerConfig.JSON.readValue(PrivateWorkerFiles.readSecret(identityFile, 4096), Identity.class);
                    if (identity.credential() == null || !identity.credential().matches("[A-Za-z0-9_-]{43}")) throw new IOException("Invalid Worker identity");
                } else {
                    identity = new Identity(RemoteCoordinator.newSecret(), null);
                    saveIdentity();
                }
                store = new SqliteExecutionStore(directory.resolve("execution.db"));
                // Restart never starts work accepted by an earlier process, even if it died before claim.
                store.recoverInterrupted(Instant.now());
                List<UUID> queued = new ArrayList<>();
                for (long offset = 0; ; offset += 1000) {
                    List<ManagedRun> page = store.listRuns(null, 1000, offset);
                    page.stream().filter(run -> run.run().state() == RunState.QUEUED).map(run -> run.run().id()).forEach(queued::add);
                    if (page.size() < 1000) break;
                }
                for (UUID id : queued) store.cancelRun(id, Instant.now());
                executions = new ExecutionService(store, 1, List.of(new StubRuntime(), new NativeRuntime(config.nativeOptions())));
                http = new RemoteWorkerHttp(config);
                watchdog = Executors.newSingleThreadScheduledExecutor(work -> {
                    Thread thread = new Thread(work, "execvori-worker-lease-watchdog"); thread.setDaemon(true); return thread;
                });
                watchdog.scheduleWithFixedDelay(this::checkDeadline, 25, 25, TimeUnit.MILLISECONDS);
            } catch (Exception error) { close(); throw error; }
        }

        void run() throws Exception {
            if (hostOwnership.pendingLease() != null) {
                throw new IOException("A previous lease needs local inspect/reconcile before reconnecting this Worker");
            }
            for (var workspace : config.workspaces().values()) for (String runtime : workspace.runtimes()) {
                if (executions.runtimeStatuses().stream().noneMatch(status -> status.id().equals(runtime) && status.available())) {
                    throw new IOException("A configured runtime is unavailable on this Worker host");
                }
            }
            enroll();
            List<Workspace> catalogue = config.workspaces().values().stream()
                    .sorted(java.util.Comparator.comparing(RemoteWorkerConfig.WorkspaceConfig::id))
                    .map(RemoteWorkerConfig.WorkspaceConfig::advertised).toList();
            while (!closing.get()) {
                try {
                    Worker worker = value(http.post("hello", Map.of("bootId", bootId, "workspaces", catalogue), identity.credential()), Worker.class);
                    if (!worker.id().equals(identity.workerId()) || !bootId.equals(worker.bootId()) || worker.revokedAt() != null) {
                        throw new IOException("Worker identity handshake did not match");
                    }
                    break;
                } catch (RemoteWorkerHttp.Refused refused) { throw refused; }
                catch (RemoteWorkerHttp.TemporaryFailure temporary) { connectionLost(); Thread.sleep(500); }
            }
            System.out.println("Worker connected: " + identity.workerId() + "; boot " + bootId + "; one active lease");
            while (!closing.get() && !leaseExpired.get()) {
                try {
                    if (current == null) {
                        long started = System.nanoTime();
                        PollReply reply = value(http.post("poll", Map.of("bootId", bootId), identity.credential()), PollReply.class);
                        if (reply.lease() != null) receive(reply.lease(), reply.leaseSeconds(), started);
                        else Thread.sleep(300);
                    } else {
                        if (System.nanoTime() >= nextHeartbeat) heartbeat();
                        if (current != null && !leaseExpired.get()) forward();
                        Thread.sleep(25);
                    }
                    connectionWarning = false;
                } catch (RemoteWorkerHttp.Refused refused) {
                    requestStop();
                    throw refused;
                } catch (RemoteWorkerHttp.TemporaryFailure temporary) {
                    connectionLost();
                    Thread.sleep(250);
                }
            }
            if (leaseExpired.get()) throw new IOException("Worker lease expired; the accepted attempt is retained for inspection");
        }

        private void enroll() throws Exception {
            if (identity.workerId() != null) return;
            if (config.enrollmentTokenFile() == null) throw new IOException("Initial enrollment requires a private token file");
            String token = new String(PrivateWorkerFiles.readSecret(config.enrollmentTokenFile(), 256), StandardCharsets.UTF_8).strip();
            if (!token.matches("[A-Za-z0-9_-]{43}")) throw new IOException("Invalid enrollment token file");
            while (!closing.get()) {
                try {
                    Worker worker = value(http.post("enroll", Map.of("token", token, "credential", identity.credential()), null), Worker.class);
                    if (worker.id() == null || worker.revokedAt() != null) throw new IOException("Enrollment was not accepted");
                    identity = new Identity(identity.credential(), worker.id());
                    saveIdentity();
                    return;
                } catch (RemoteWorkerHttp.Refused refused) { throw refused; }
                catch (RemoteWorkerHttp.TemporaryFailure temporary) { connectionLost(); Thread.sleep(500); }
            }
        }

        private void receive(Lease lease, int seconds, long requestStarted) throws Exception {
            if (!identity.workerId().equals(lease.workerId()) || !bootId.equals(lease.bootId())
                    || (lease.state() != LeaseState.ACTIVE && lease.state() != LeaseState.CANCELING)
                    || lease.generation() < 1 || lease.bindingRevision() < 1) throw new IOException("Invalid remote lease identity");
            var workspace = config.workspaces().get(lease.workspaceId());
            if (workspace == null || !workspace.runtimes().contains(lease.runtimeId())) {
                throw new IOException("Lease requested an unauthorized workspace or runtime");
            }
            workspace.verify();
            renew(seconds, requestStarted);
            Path journalPath = journalPath(lease.id());
            if (Files.exists(journalPath, LinkOption.NOFOLLOW_LINKS)) {
                // A repeated response is meaningful only while this process still owns the same journal.
                // Completed/previous-boot records are evidence, never authority to execute again.
                throw new IOException("A previously accepted lease cannot be started again");
            }
            current = new Journal(lease, null, 0, 1, null, 0, Map.of(), false);
            saveJournal(current);
            hostOwnership.begin(lease.id());
            UUID projectId = named(identity.workerId() + ":workspace:" + workspace.id());
            UUID sessionId = named(identity.workerId() + ":lease-session:" + lease.id());
            if (store.findProject(projectId).isEmpty()) {
                store.createProject(new Project(projectId, "Worker / " + workspace.id(), workspace.path(), Instant.now()));
            }
            if (!store.findProject(projectId).orElseThrow().workspace().equals(workspace.path())) throw new IOException("Worker project identity changed");
            executions.authorizeWorkspace(projectId, workspace.path().toString(), true);
            if (store.findSession(sessionId).isEmpty()) store.createSession(new Session(sessionId, projectId, lease.runtimeId(), Instant.now()));
            synchronized (startGate) {
                if (closing.get() || leaseExpired.get() || System.nanoTime() >= deadline) throw new IOException("Lease expired before local dispatch");
                if (lease.cancelRequested()) {
                    current = current.pending(Frame.finished(1, RunState.CANCELED, "Canceled before Worker dispatch", true), 0, codec);
                    saveJournal(current);
                } else {
                    ManagedRun run = executions.startRun(sessionId, lease.prompt(), "normal", "remote-lease:" + lease.id());
                    current = current.withRun(run.run().id());
                    saveJournal(current);
                }
            }
            nextHeartbeat = 0;
        }

        private void heartbeat() throws Exception {
            Journal journal = current;
            if (journal == null) return;
            long started = System.nanoTime();
            HeartbeatReply reply = value(http.post("heartbeat", leaseBody(journal.lease()), identity.credential()), HeartbeatReply.class);
            if (reply.state() == LeaseState.UNCERTAIN || reply.state() == LeaseState.RECONCILED) {
                requestStop();
                leaseExpired.set(true);
                return;
            }
            if (reply.state() == LeaseState.FINISHED) {
                // A terminal ACK can be lost: retransmit the exact persisted completion frame below.
                if (journal.pendingFrame() == null || codec.decode(journal.pendingFrame()).kind() != FrameKind.FINISHED) {
                    throw new IOException("Remote completion is inconsistent with the Worker journal");
                }
            } else renew(reply.leaseSeconds(), started);
            nextHeartbeat = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(250, Math.min(3000, reply.leaseSeconds() * 1000L / 3)));
            if (reply.cancelRequested()) requestStop();
            if (journal.localRunId() == null) return;
            for (Decision decision : reply.decisions()) {
                Long sequence = journal.approvalFrames().get(decision.requestId());
                if (sequence == null || sequence.longValue() != decision.frameSequence()) throw new IOException("Approval decision has no matching Worker request");
                UUID id = UUID.fromString(decision.requestId());
                var approval = store.findApproval(id).orElseThrow(() -> new IOException("Local approval is missing"));
                if (!approval.runId().equals(journal.localRunId())) throw new IOException("Approval belongs to another attempt");
                if (reply.cancelRequested() || leaseExpired.get() || System.nanoTime() >= deadline) continue;
                if (approval.status() == ApprovalStatus.PENDING) executions.decide(id, decision.approved());
                else if (approval.status() != (decision.approved() ? ApprovalStatus.APPROVED : ApprovalStatus.DENIED)
                        && approval.status() != ApprovalStatus.EXPIRED) throw new IOException("Approval resolution changed");
            }
        }

        private void forward() throws Exception {
            Journal journal = current;
            if (journal == null) return;
            if (journal.pendingFrame() == null) {
                if (journal.localRunId() == null) return;
                List<RuntimeEvent> events = executions.events(journal.localRunId(), journal.cursor(), 100).events();
                long cursor = journal.cursor();
                Frame frame = null;
                for (RuntimeEvent event : events) {
                    if (event.sequence() != cursor + 1) throw new IOException("Local durable event history has a gap");
                    if (event.payload() instanceof EventPayload.RunFinished finished) {
                        if (executions.executionActive(journal.localRunId())) break;
                        UUID projectId = executions.session(executions.run(journal.localRunId()).run().sessionId()).projectId();
                        if (executions.executionGuard(projectId) != null) {
                            frame = Frame.uncertain(journal.nextSequence(), "The Worker retained an unresolved workspace guard");
                        } else frame = Frame.finished(journal.nextSequence(), finished.state(), finished.summary(), true);
                    } else if (event.payload() instanceof EventPayload.ApprovalRequested approval) {
                        frame = Frame.approval(journal.nextSequence(), new RuntimeApproval(approval.approvalId().toString(),
                                "Worker / " + journal.lease().runtimeId(), approval.description()));
                    } else if (event.payload() instanceof EventPayload.TextDelta || event.payload() instanceof EventPayload.ToolUpdated
                            || event.payload() instanceof EventPayload.Artifact || event.payload() instanceof EventPayload.ModelUsage) {
                        frame = Frame.event(journal.nextSequence(), event.payload());
                    }
                    cursor = event.sequence();
                    if (frame != null) break;
                }
                if (frame == null && executions.run(journal.localRunId()).run().state() == RunState.PAUSED
                        && !executions.executionActive(journal.localRunId())) {
                    frame = Frame.uncertain(journal.nextSequence(), "Worker execution paused with unconfirmed effects or cleanup; inspect local history");
                }
                if (frame != null) journal = journal.pending(frame, cursor, codec);
                else if (cursor != journal.cursor()) journal = journal.advanced(cursor);
                if (journal != current) { current = journal; saveJournal(journal); }
            }
            if (journal.pendingFrame() == null) return;
            Frame frame = codec.decode(journal.pendingFrame());
            Map<String, Object> body = new LinkedHashMap<>(leaseBody(journal.lease()));
            body.put("frame", RemoteWorkerConfig.JSON.readTree(journal.pendingFrame()));
            FrameAck ack = value(http.post("frame", body, identity.credential()), FrameAck.class);
            if (ack.sequence() != frame.sequence() || ack.lastSequence() != frame.sequence()) {
                throw new IOException("Worker frame acknowledgment does not match its durable sequence");
            }
            Journal acknowledged = journal.acknowledged(frame);
            saveJournal(acknowledged);
            current = acknowledged;
            if (ack.state() == LeaseState.UNCERTAIN || ack.state() == LeaseState.RECONCILED) requestStop();
            if (acknowledged.completed()) {
                if (frame.kind() == FrameKind.FINISHED && frame.cleanupConfirmed()) hostOwnership.stopped(journal.lease().id());
                System.out.println("Worker retained outcome for lease " + journal.lease().id() + ": " + frame.kind());
                current = null;
                deadline = Long.MAX_VALUE;
            }
        }

        private void renew(int seconds, long requestStarted) throws IOException {
            if (seconds < 1 || seconds > 300) throw new IOException("Invalid remaining lease budget");
            long until = requestStarted + TimeUnit.SECONDS.toNanos(seconds);
            if (System.nanoTime() >= until || leaseExpired.get()) throw new IOException("Lease response arrived after its budget");
            deadline = until;
        }

        private void checkDeadline() {
            if (current != null && System.nanoTime() >= deadline && leaseExpired.compareAndSet(false, true)) requestStop();
        }

        private void requestStop() {
            synchronized (startGate) {
                Journal journal = current;
                if (journal == null || journal.localRunId() == null || executions == null) return;
                try {
                    ManagedRun run = executions.run(journal.localRunId());
                    if (!run.run().state().isTerminal() && run.run().state() != RunState.PAUSED) executions.cancel(journal.localRunId());
                } catch (RuntimeException unconfirmed) {
                    leaseExpired.set(true);
                }
            }
        }

        private Map<String, Object> leaseBody(Lease lease) {
            return Map.of("bootId", bootId, "leaseId", lease.id(), "generation", lease.generation());
        }
        private Path journalPath(UUID id) { return journals.resolve(id + ".json"); }
        private void saveJournal(Journal value) throws IOException {
            PrivateWorkerFiles.write(journalPath(value.lease().id()), RemoteWorkerConfig.JSON.writeValueAsBytes(value));
        }
        private void saveIdentity() throws IOException { PrivateWorkerFiles.write(directory.resolve("identity.json"), RemoteWorkerConfig.JSON.writeValueAsBytes(identity)); }
        private static <T> T value(JsonNode node, Class<T> type) throws IOException { return RemoteWorkerConfig.JSON.treeToValue(node, type); }
        private static UUID named(String value) { return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8)); }
        private void connectionLost() {
            if (!connectionWarning) {
                System.err.println("Worker channel response is unconfirmed; retained frames may be retried, accepted execution is never replayed.");
                connectionWarning = true;
            }
        }

        void inspect() throws IOException {
            List<Map<String, Object>> evidence = new ArrayList<>();
            try (var paths = Files.list(journals)) {
                for (Path path : paths.filter(item -> item.getFileName().toString().endsWith(".json")).sorted().toList()) {
                    Journal journal = recoverLocalRun(RemoteWorkerConfig.JSON.readValue(PrivateWorkerFiles.readBounded(path, 4_194_304), Journal.class));
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("leaseId", journal.lease().id()); row.put("controllerRunId", journal.lease().runId());
                    row.put("workspaceId", journal.lease().workspaceId()); row.put("localRunId", journal.localRunId());
                    row.put("completed", journal.completed()); row.put("acknowledgedSequence", journal.nextSequence() - 1);
                    row.put("localState", journal.localRunId() == null ? "NOT_STARTED" : executions.run(journal.localRunId()).run().state().name());
                    evidence.add(row);
                }
            }
            System.out.println(RemoteWorkerConfig.JSON.writeValueAsString(evidence));
        }

        void reconcile(UUID leaseId) throws IOException {
            Journal journal = recoverLocalRun(RemoteWorkerConfig.JSON.readValue(PrivateWorkerFiles.readBounded(journalPath(leaseId), 4_194_304), Journal.class));
            if (!journal.lease().id().equals(leaseId)) throw new IOException("Journal identity is invalid");
            if (journal.localRunId() != null) {
                ManagedRun run = executions.run(journal.localRunId());
                UUID projectId = executions.session(run.run().sessionId()).projectId();
                if (executions.executionGuard(projectId) != null) executions.reconcileWorkspace(projectId, journal.localRunId(), true);
                if (!run.run().state().isTerminal()) executions.cancel(journal.localRunId());
            }
            saveJournal(journal.reconciled());
            hostOwnership.stopped(leaseId);
            System.out.println(RemoteWorkerConfig.JSON.writeValueAsString(Map.of("leaseId", leaseId, "localStoppedConfirmed", true,
                    "next", "Reconcile the matching lease in the controller after reviewing the remote workspace")));
        }

        private Journal recoverLocalRun(Journal journal) throws IOException {
            if (identity.workerId() == null || !identity.workerId().equals(journal.lease().workerId())) {
                throw new IOException("Worker journal belongs to another identity");
            }
            UUID sessionId = named(identity.workerId() + ":lease-session:" + journal.lease().id());
            var found = store.findIdempotentRun(IdempotencyRequest.of("start", sessionId,
                    "remote-lease:" + journal.lease().id(), journal.lease().prompt(), "normal"));
            if (journal.localRunId() != null) {
                if (found.isEmpty() || !found.get().run().id().equals(journal.localRunId())) {
                    throw new IOException("Worker journal and durable submission identity disagree");
                }
                return journal;
            }
            // startRun may have committed before the journal's pointer was saved. Lookup is
            // read-only with respect to execution: never call startRun during crash recovery.
            if (found.isPresent()) {
                Journal recovered = journal.withRun(found.get().run().id());
                saveJournal(recovered);
                return recovered;
            }
            return journal;
        }

        @Override public void close() {
            if (!closing.compareAndSet(false, true)) return;
            requestStop();
            if (watchdog != null) watchdog.shutdownNow();
            if (http != null) http.close();
            try { if (executions != null) executions.close(); }
            finally {
                try { if (store != null) store.close(); }
                finally {
                    try { if (hostOwnership != null) hostOwnership.close(); } catch (IOException ignored) { }
                    try { if (ownership != null && ownership.isValid()) ownership.release(); } catch (IOException ignored) { }
                    try { if (ownershipChannel != null) ownershipChannel.close(); } catch (IOException ignored) { }
                }
            }
        }
    }
}
