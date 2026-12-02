package io.execvori.control.access;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Human supervision identities are independent of local browser and execution Worker authority. */
public final class RemoteAccessProtocol {
    private RemoteAccessProtocol() { }

    public enum Role { VIEWER, OPERATOR }
    public enum AuditAction {
        INVITATION_CREATED, INVITATION_REVOKED, PAIRED, DEVICE_REVOKED, LOGOUT,
        APPROVAL_ALLOW, APPROVAL_DENY, RUN_CANCEL, ACCESS_DENIED
    }
    public enum AuditOutcome { REQUESTED, SUCCEEDED, UNCONFIRMED, DENIED }

    public record Device(UUID id, String name, Role role, List<UUID> projectIds, Instant createdAt,
                         Instant expiresAt, Instant revokedAt, Instant lastSeenAt) {
        public Device { projectIds = List.copyOf(projectIds); }
    }

    public record InvitationView(UUID id, String name, Role role, List<UUID> projectIds,
                                 Instant createdAt, Instant expiresAt, int sessionSeconds,
                                 Instant consumedAt, Instant revokedAt, UUID deviceId) {
        public InvitationView { projectIds = List.copyOf(projectIds); }
    }

    /** The plaintext token is returned once to the local operator; it is never stored. */
    public record Invitation(UUID id, String token, String name, Role role, List<UUID> projectIds,
                             Instant createdAt, Instant expiresAt, int sessionSeconds) {
        public Invitation { projectIds = List.copyOf(projectIds); }
        @Override public String toString() {
            return "Invitation[id=" + id + ", token=<redacted>, role=" + role + ", expiresAt=" + expiresAt + "]";
        }
    }

    /** Internal transport result. The credential must only be placed in the protected cookie. */
    public record Enrollment(Device device, String credential, String csrfToken) {
        @Override public String toString() {
            return "Enrollment[device=" + device.id() + ", credential=<redacted>, csrfToken=<redacted>]";
        }
    }

    public record ProjectView(UUID id, String name, Instant createdAt) { }

    /** Fixed action/outcome values and identifiers only; no token, request content or path. */
    public record AuditEntry(long sequence, UUID id, UUID deviceId, AuditAction action,
                             UUID resourceId, AuditOutcome outcome, Instant createdAt,
                             Instant completedAt) { }
}
