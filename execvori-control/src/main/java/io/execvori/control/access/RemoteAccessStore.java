package io.execvori.control.access;

import static io.execvori.control.access.RemoteAccessProtocol.*;

import io.execvori.domain.ManagedRun;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Durable human-device identities. Raw credentials and invitation tokens never cross this API. */
public interface RemoteAccessStore {
    /** A dedicated gate shared by service instances, never the store's JDBC monitor. */
    Object remoteAccessGate();

    void createAccessInvitation(InvitationView invitation, String tokenHash);
    List<InvitationView> listAccessInvitations(int limit, long offset);
    InvitationView revokeAccessInvitation(UUID id, Instant now);
    Device pairAccessInvitation(String tokenHash, UUID deviceId, String credentialHash, Instant now);
    Optional<Device> authenticateAccess(String credentialHash, Instant now);
    List<Device> listAccessDevices(int limit, long offset);
    Device revokeAccessDevice(UUID id, UUID actor, AuditAction action, Instant now);
    AuditEntry beginAccessAudit(UUID id, UUID deviceId, AuditAction action, UUID resourceId, Instant now);
    void finishAccessAudit(UUID id, AuditOutcome outcome, Instant now);
    List<AuditEntry> listAccessAudit(int limit, long offset);
    /** Read-only receipt lookup. The caller supplies a current device-scoped key and verifies project scope. */
    Optional<ManagedRun> findAccessTaskSubmission(String operation, UUID targetId, String requestKey);
}
