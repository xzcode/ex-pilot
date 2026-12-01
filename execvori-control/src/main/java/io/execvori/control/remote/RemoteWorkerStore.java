package io.execvori.control.remote;

import static io.execvori.control.remote.RemoteProtocol.*;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** All acknowledgements follow a durable transaction; credentials enter only as digests. */
public interface RemoteWorkerStore {
    void createRemoteEnrollment(UUID id, String name, String tokenHash, Instant expiresAt, Instant now);
    Worker enrollRemote(String tokenHash, String credentialHash, Instant now);
    Optional<Worker> authenticateRemote(String credentialHash);
    List<Worker> listRemoteWorkers(int limit, long offset);
    Optional<Worker> findRemoteWorker(UUID id);
    Worker helloRemote(UUID workerId, UUID bootId, List<Workspace> workspaces, Instant now);
    Worker revokeRemote(UUID workerId, Instant now);
    Optional<Binding> findRemoteBinding(UUID projectId);
    Binding bindRemote(UUID projectId, UUID workerId, String workspaceId, String runtimeId, Instant now);
    Optional<Lease> createRemoteLease(UUID runId, UUID projectId, String prompt, Instant now, Duration duration);
    Optional<Lease> pollRemote(UUID workerId, UUID bootId, Instant now, Duration duration);
    Lease heartbeatRemote(UUID workerId, UUID bootId, UUID leaseId, long generation, Instant now, Duration duration);
    FrameAck appendRemoteFrame(UUID workerId, UUID bootId, UUID leaseId, long generation, Frame frame, Instant now);
    List<Lease> listRemoteLeases(UUID workerId, int limit, long offset);
    Optional<Lease> findRemoteLease(UUID leaseId);
    Optional<Lease> findRemoteLeaseForRun(UUID runId);
    List<StoredFrame> remoteFrames(UUID leaseId, long after, int limit);
    void processedRemoteFrame(UUID leaseId, long sequence);
    void saveRemoteDecision(UUID leaseId, Decision decision);
    List<Decision> remoteDecisions(UUID leaseId);
    Lease cancelRemoteLease(UUID leaseId, Instant now, Duration duration);
    Lease uncertainRemoteLease(UUID leaseId, String reason, Instant now);
    Lease reconcileRemoteLease(UUID leaseId, Instant now);
    void recoverRemoteLeases(Instant now);
    void expireRemoteLeases(Instant now);
}
