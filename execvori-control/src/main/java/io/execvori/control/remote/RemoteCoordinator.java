package io.execvori.control.remote;

import static io.execvori.control.remote.RemoteProtocol.*;
import io.execvori.control.store.ExecutionStore;
import io.execvori.control.store.StoreConflictException;
import io.execvori.control.store.StoreNotFoundException;
import io.execvori.domain.RunState;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Shared local management and authenticated worker transport boundary. */
public final class RemoteCoordinator {
    private final RemoteWorkerStore store;
    private final ExecutionStore executions;
    private final Duration duration;
    public RemoteCoordinator(RemoteWorkerStore store, ExecutionStore executions, Duration duration) {
        this.store = Objects.requireNonNull(store); this.executions = Objects.requireNonNull(executions);
        this.duration = Objects.requireNonNull(duration);
        if (duration.toMillis() < 5000 || duration.toMillis() > 300_000 || duration.toMillis() % 1000 != 0)
            throw new IllegalArgumentException("Remote lease duration must be 5..300 whole seconds");
        store.recoverRemoteLeases(Instant.now());
    }
    public Enrollment createEnrollment(String name, int ttlSeconds) {
        requireText(name, 120, "worker name");
        if (ttlSeconds < 30 || ttlSeconds > 3600) throw new IllegalArgumentException("Enrollment lifetime must be 30..3600 seconds");
        UUID id = UUID.randomUUID(); String token = newSecret(); Instant now = Instant.now();
        Instant expires = now.plusSeconds(ttlSeconds);
        store.createRemoteEnrollment(id, name, digest(token), expires, now);
        return new Enrollment(id, token, expires);
    }
    public Worker enroll(String token, String credential) {
        requireSecret(token); requireSecret(credential);
        return store.enrollRemote(digest(token), digest(credential), Instant.now());
    }
    public List<Worker> workers(int limit, long offset) { return store.listRemoteWorkers(limit, offset); }
    public Worker worker(UUID id) { return store.findRemoteWorker(id).orElseThrow(() -> new StoreNotFoundException("Worker not found")); }
    public Worker revoke(UUID id) { return store.revokeRemote(id, Instant.now()); }
    public Worker hello(String credential, UUID bootId, List<Workspace> workspaces) {
        if (bootId == null || workspaces == null || workspaces.stream().anyMatch(Objects::isNull)) throw new IllegalArgumentException("Worker hello requires boot identity and workspace catalogue");
        List<Workspace> copy = List.copyOf(workspaces);
        if (copy.isEmpty() || copy.size() > 128 || copy.stream().map(Workspace::id).distinct().count() != copy.size())
            throw new IllegalArgumentException("Worker workspace catalogue is invalid");
        return store.helloRemote(authenticate(credential).id(), bootId, copy, Instant.now());
    }
    public PollReply poll(String credential, UUID bootId) {
        UUID id = authenticate(credential).id();
        Instant now = Instant.now();
        Lease lease = store.pollRemote(id, Objects.requireNonNull(bootId), now, duration).orElse(null);
        return new PollReply(lease, lease == null ? seconds() : remaining(lease, now));
    }
    public HeartbeatReply heartbeat(String credential, UUID bootId, UUID leaseId, long generation) {
        Instant now = Instant.now();
        Lease lease = store.heartbeatRemote(authenticate(credential).id(), bootId, leaseId, generation, now, duration);
        return new HeartbeatReply(lease.state(), lease.cancelRequested(), remaining(lease, now), store.remoteDecisions(lease.id()));
    }
    public FrameAck frame(String credential, UUID bootId, UUID leaseId, long generation, Frame frame) {
        return store.appendRemoteFrame(authenticate(credential).id(), bootId, leaseId, generation, frame, Instant.now());
    }
    public Binding binding(UUID projectId) { return store.findRemoteBinding(projectId).orElse(null); }
    public Binding bind(UUID projectId, UUID workerId, String workspaceId, String runtimeId) {
        requireAlias(workspaceId);
        if (runtimeId == null || !List.of("stub", "native-api").contains(runtimeId)) throw new IllegalArgumentException("Unsupported remote profile");
        return store.bindRemote(projectId, workerId, workspaceId, runtimeId, Instant.now());
    }
    public List<Lease> leases(UUID workerId, int limit, long offset) { store.expireRemoteLeases(Instant.now()); return store.listRemoteLeases(workerId, limit, offset); }
    public Lease lease(UUID id) { store.expireRemoteLeases(Instant.now()); return store.findRemoteLease(id).orElseThrow(() -> new StoreNotFoundException("Remote lease not found")); }
    public Lease reconcile(UUID leaseId, boolean confirmedStopped) {
        if (!confirmedStopped) throw new IllegalArgumentException("Confirm that the remote runtime and its tools have stopped");
        return store.reconcileRemoteLease(leaseId, Instant.now());
    }
    public void reconcileRun(UUID runId, boolean confirmedStopped) {
        if (!confirmedStopped) throw new IllegalArgumentException("Confirm remote execution stopped");
        store.findRemoteLeaseForRun(runId).ifPresent(lease -> reconcile(lease.id(), true));
    }
    Lease offer(UUID runId, UUID projectId, String prompt) {
        store.expireRemoteLeases(Instant.now());
        return store.createRemoteLease(runId, projectId, prompt, Instant.now(), duration).orElse(null);
    }
    List<StoredFrame> frames(UUID leaseId, long after) { return store.remoteFrames(leaseId, after, 100); }
    void processed(UUID leaseId, long sequence) { store.processedRemoteFrame(leaseId, sequence); }
    void decision(UUID leaseId, Decision decision) { store.saveRemoteDecision(leaseId, decision); }
    void cancel(UUID leaseId) { store.cancelRemoteLease(leaseId, Instant.now(), duration); }
    void uncertain(UUID leaseId, String reason) { store.uncertainRemoteLease(leaseId, reason, Instant.now()); }
    boolean cancellationRequested(UUID runId) { return executions.findRun(runId).orElseThrow().cancellationRequestedAt() != null; }
    boolean runActive(UUID runId) {
        var run = executions.findRun(runId).orElseThrow().run();
        return run.state() == RunState.RUNNING || run.state() == RunState.WAITING_APPROVAL;
    }
    private Worker authenticate(String credential) {
        requireSecret(credential);
        return store.authenticateRemote(digest(credential)).filter(worker -> worker.revokedAt() == null)
                .orElseThrow(() -> new SecurityException("Worker authentication required"));
    }
    private int seconds() { return Math.toIntExact(duration.toSeconds()); }
    private int remaining(Lease lease, Instant now) {
        if (lease.state() != LeaseState.ACTIVE && lease.state() != LeaseState.CANCELING && lease.state() != LeaseState.OFFERED) return 0;
        return (int)Math.max(0, Math.min(seconds(), Duration.between(now,lease.expiresAt()).toSeconds()));
    }
    public static String newSecret() { byte[] bytes = new byte[32]; new SecureRandom().nextBytes(bytes); return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes); }
    public static String digest(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static void requireSecret(String value) {
        if (value == null || !value.matches("[A-Za-z0-9_-]{43}")) throw new SecurityException("Worker authentication required");
        try { if (Base64.getUrlDecoder().decode(value).length != 32) throw new IllegalArgumentException(); }
        catch (IllegalArgumentException bad) { throw new SecurityException("Worker authentication required"); }
    }
}
