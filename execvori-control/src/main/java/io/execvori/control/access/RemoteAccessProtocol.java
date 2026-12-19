package io.execvori.control.access;

import io.execvori.domain.ManagedRun;
import io.execvori.domain.Session;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Human supervision identities are independent of local browser and execution Worker authority. */
public final class RemoteAccessProtocol {
    private RemoteAccessProtocol() { }

    public enum Role { VIEWER, OPERATOR }
    public enum AuditAction {
        INVITATION_CREATED, INVITATION_REVOKED, PAIRED, DEVICE_REVOKED, LOGOUT,
        APPROVAL_ALLOW, APPROVAL_DENY, RUN_CANCEL, RUN_START, RUN_FOLLOW_UP, ACCESS_DENIED
    }
    public enum AuditOutcome { REQUESTED, SUCCEEDED, UNCONFIRMED, DENIED }

    public record Device(UUID id, String name, Role role, List<UUID> projectIds, Instant createdAt,
                         Instant expiresAt, Instant revokedAt, Instant lastSeenAt, boolean allowTaskCreation) {
        public Device { projectIds = List.copyOf(projectIds); taskCapability(role, allowTaskCreation); }
        public Device(UUID id, String name, Role role, List<UUID> projectIds, Instant createdAt,
                      Instant expiresAt, Instant revokedAt, Instant lastSeenAt) {
            this(id, name, role, projectIds, createdAt, expiresAt, revokedAt, lastSeenAt, false);
        }
    }

    public record InvitationView(UUID id, String name, Role role, List<UUID> projectIds,
                                 Instant createdAt, Instant expiresAt, int sessionSeconds,
                                 Instant consumedAt, Instant revokedAt, UUID deviceId, boolean allowTaskCreation) {
        public InvitationView { projectIds = List.copyOf(projectIds); taskCapability(role, allowTaskCreation); }
        public InvitationView(UUID id, String name, Role role, List<UUID> projectIds,
                              Instant createdAt, Instant expiresAt, int sessionSeconds,
                              Instant consumedAt, Instant revokedAt, UUID deviceId) {
            this(id, name, role, projectIds, createdAt, expiresAt, sessionSeconds, consumedAt, revokedAt, deviceId, false);
        }
    }

    /** The plaintext token is returned once to the local operator; it is never stored. */
    public record Invitation(UUID id, String token, String name, Role role, List<UUID> projectIds,
                             Instant createdAt, Instant expiresAt, int sessionSeconds, boolean allowTaskCreation) {
        public Invitation { projectIds = List.copyOf(projectIds); taskCapability(role, allowTaskCreation); }
        public Invitation(UUID id, String token, String name, Role role, List<UUID> projectIds,
                          Instant createdAt, Instant expiresAt, int sessionSeconds) {
            this(id, token, name, role, projectIds, createdAt, expiresAt, sessionSeconds, false);
        }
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

    /** Display text may come from a same-input retry ancestor; source/hash describe only a direct follow-up. */
    public record ConversationContext(UUID runId, String userPrompt, UUID sourceRunId, String contextSha256) { }

    /** A lookup observes an existing committed submission; an absent receipt never proves nonexecution. */
    public record TaskReceipt(UUID requestId, String operation, UUID targetId, boolean found,
                              ManagedRun attempt, Session session, String prompt, String contextSha256) { }

    /** Fixed action/outcome values and identifiers only; no token, request content or path. */
    public record AuditEntry(long sequence, UUID id, UUID deviceId, AuditAction action,
                             UUID resourceId, AuditOutcome outcome, Instant createdAt,
                             Instant completedAt) { }

    private static void taskCapability(Role role, boolean allowed) {
        if (allowed && role != Role.OPERATOR)
            throw new IllegalArgumentException("Task creation requires an explicit OPERATOR invitation");
    }
}
