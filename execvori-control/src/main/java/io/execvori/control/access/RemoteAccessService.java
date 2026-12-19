package io.execvori.control.access;

import static io.execvori.control.access.RemoteAccessProtocol.*;

import io.execvori.control.ExecutionService;
import io.execvori.control.WorkspaceAuthorizationException;
import io.execvori.control.store.EventPage;
import io.execvori.control.store.ExecutionStore;
import io.execvori.control.store.StoreNotFoundException;
import io.execvori.control.teams.TeamStore;
import io.execvori.domain.Approval;
import io.execvori.domain.ManagedRun;
import io.execvori.domain.RunArtifact;
import io.execvori.domain.Session;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Narrow human supervision service. The dedicated gate orders authorization/actions/revocation
 * without holding the SQLite monitor while entering ExecutionService's dispatch gate.
 */
public final class RemoteAccessService {
    private static final String INVITATION_DOMAIN = "execvori-human-invitation-v1\0";
    private static final String SESSION_DOMAIN = "execvori-human-session-v1\0";
    private static final String CSRF_DOMAIN = "execvori-human-csrf-v1\0";
    private static final int MAX_CONVERSATION_ANCESTORS = 128;
    private final ExecutionStore executionStore;
    private final RemoteAccessStore store;
    private final ExecutionService executions;
    private final Clock clock;
    private final Object gate;
    private final SecureRandom random = new SecureRandom();

    public RemoteAccessService(ExecutionStore store, ExecutionService executions) {
        this(store, executions, Clock.systemUTC());
    }

    public RemoteAccessService(ExecutionStore store, ExecutionService executions, Clock clock) {
        this.executionStore = Objects.requireNonNull(store);
        if (!(store instanceof RemoteAccessStore access)) {
            throw new IllegalArgumentException("The execution store must support remote human access");
        }
        this.store = access;
        this.executions = Objects.requireNonNull(executions);
        this.clock = Objects.requireNonNull(clock);
        this.gate = Objects.requireNonNull(access.remoteAccessGate());
        if (gate == store) throw new IllegalArgumentException("The access gate must be independent of the execution store monitor");
    }

    public Invitation createInvitation(String name, Role role, List<UUID> projectIds,
                                       int ttlSeconds, int sessionSeconds) {
        return createInvitation(name, role, projectIds, ttlSeconds, sessionSeconds, false);
    }

    public Invitation createInvitation(String name, Role role, List<UUID> projectIds,
                                       int ttlSeconds, int sessionSeconds, boolean allowTaskCreation) {
        name = name(name);
        if (role == null) throw new IllegalArgumentException("role must be VIEWER or OPERATOR");
        if (projectIds == null || projectIds.isEmpty() || projectIds.size() > 100
                || projectIds.stream().anyMatch(Objects::isNull) || new HashSet<>(projectIds).size() != projectIds.size()) {
            throw new IllegalArgumentException("projectIds must contain 1..100 distinct project IDs");
        }
        List<UUID> projects = List.copyOf(projectIds);
        if (ttlSeconds < 30 || ttlSeconds > 3600 || sessionSeconds < 60 || sessionSeconds > 604800) {
            throw new IllegalArgumentException("Invitation lifetime must be 30..3600 seconds and session lifetime 60..604800 seconds");
        }
        synchronized (gate) {
            for (UUID project : projects) executions.project(project);
            Instant now = clock.instant();
            String token = secret();
            InvitationView invitation = new InvitationView(UUID.randomUUID(), name, role, projects,
                    now, now.plusSeconds(ttlSeconds), sessionSeconds, null, null, null, allowTaskCreation);
            store.createAccessInvitation(invitation, digest(INVITATION_DOMAIN, token));
            return new Invitation(invitation.id(), token, name, role, projects,
                    invitation.createdAt(), invitation.expiresAt(), sessionSeconds, allowTaskCreation);
        }
    }

    public List<InvitationView> invitations(int limit, long offset) {
        page(limit, offset);
        synchronized (gate) { return store.listAccessInvitations(limit, offset); }
    }

    /** Local team administration still creates the original single-use M9 credential, with a frozen member ceiling. */
    public Invitation createTeamInvitation(UUID memberId, String name, int ttlSeconds, int sessionSeconds) {
        return createTeamInvitation(memberId, name, ttlSeconds, sessionSeconds, false);
    }

    public Invitation createTeamInvitation(UUID memberId, String name, int ttlSeconds, int sessionSeconds,
                                           boolean allowTaskCreation) {
        name = name(name);
        if (ttlSeconds < 30 || ttlSeconds > 3600 || sessionSeconds < 60 || sessionSeconds > 604800)
            throw new IllegalArgumentException("Invitation lifetime must be 30..3600 seconds and session lifetime 60..604800 seconds");
        if (!(executionStore instanceof TeamStore teams)) throw new IllegalArgumentException("Team governance is unavailable");
        synchronized (gate) {
            var member = teams.findTeamMember(Objects.requireNonNull(memberId))
                    .orElseThrow(() -> new StoreNotFoundException("Team member not found"));
            Instant now = clock.instant(); String token = secret();
            InvitationView invitation = new InvitationView(UUID.randomUUID(), name, member.role(), member.projectIds(),
                    now, now.plusSeconds(ttlSeconds), sessionSeconds, null, null, null, allowTaskCreation);
            teams.createTeamAccessInvitation(memberId, invitation, digest(INVITATION_DOMAIN, token), now);
            return new Invitation(invitation.id(), token, name, invitation.role(), invitation.projectIds(),
                    invitation.createdAt(), invitation.expiresAt(), invitation.sessionSeconds(), allowTaskCreation);
        }
    }

    public InvitationView revokeInvitation(UUID id) {
        synchronized (gate) { return store.revokeAccessInvitation(Objects.requireNonNull(id), clock.instant()); }
    }

    public Enrollment pair(String token) {
        if (!validSecret(token)) throw pairingUnavailable();
        synchronized (gate) {
            String credential = secret();
            Device device = store.pairAccessInvitation(digest(INVITATION_DOMAIN, token), UUID.randomUUID(),
                    digest(SESSION_DOMAIN, credential), clock.instant());
            return new Enrollment(device, credential, digest(CSRF_DOMAIN, credential));
        }
    }

    public Device authenticate(String credential) {
        synchronized (gate) { return authenticated(credential); }
    }

    public String csrfToken(String credential) {
        synchronized (gate) {
            authenticated(credential);
            return digest(CSRF_DOMAIN, credential);
        }
    }

    public List<Device> devices(int limit, long offset) {
        page(limit, offset);
        synchronized (gate) { return store.listAccessDevices(limit, offset); }
    }

    public Device revokeDevice(UUID id) {
        synchronized (gate) {
            return store.revokeAccessDevice(Objects.requireNonNull(id), null, AuditAction.DEVICE_REVOKED, clock.instant());
        }
    }

    public Device logout(String credential) {
        synchronized (gate) {
            Device device = authenticated(credential);
            return store.revokeAccessDevice(device.id(), device.id(), AuditAction.LOGOUT, clock.instant());
        }
    }

    public List<AuditEntry> audit(int limit, long offset) {
        page(limit, offset);
        synchronized (gate) { return store.listAccessAudit(limit, offset); }
    }

    public List<ProjectView> projects(String credential, int limit, long offset) {
        page(limit, offset);
        synchronized (gate) {
            Device device = authenticated(credential);
            List<UUID> ids = device.projectIds();
            int start = (int) Math.min(offset, ids.size());
            int end = Math.min(ids.size(), start + limit);
            return ids.subList(start, end).stream().map(executionStore::findProject)
                    .flatMap(java.util.Optional::stream)
                    .map(p -> new ProjectView(p.id(), p.name(), p.createdAt())).toList();
        }
    }

    public List<Session> sessions(String credential, UUID projectId, int limit, long offset) {
        page(limit, offset);
        synchronized (gate) {
            Device device = authenticated(credential);
            requireProject(device, projectId);
            return executions.sessions(projectId, limit, offset);
        }
    }

    public Session session(String credential, UUID id) {
        synchronized (gate) { return scopedSession(authenticated(credential), id); }
    }

    public List<ManagedRun> runs(String credential, UUID sessionId, int limit, long offset) {
        page(limit, offset);
        if (sessionId == null) throw new IllegalArgumentException("sessionId is required for remote run listing");
        synchronized (gate) {
            scopedSession(authenticated(credential), sessionId);
            return executions.runs(sessionId, limit, offset);
        }
    }

    public ManagedRun run(String credential, UUID id) {
        synchronized (gate) { return scopedRun(authenticated(credential), id); }
    }

    /** Existing project readers may inspect conversation lineage without gaining submission authority. */
    public ConversationContext conversationContext(String credential, UUID runId) {
        synchronized (gate) {
            Device device = authenticated(credential);
            ManagedRun attempt = scopedRun(device, runId), predecessor = attempt;
            var visited = new HashSet<UUID>();
            for (int depth = 0; depth < MAX_CONVERSATION_ANCESTORS; depth++) {
                if (!visited.add(predecessor.run().id())) throw conversationUnavailable();
                var lineage = executionStore.findFollowUp(predecessor.run().id()).orElse(null);
                if (lineage != null) {
                    if (!lineage.childRunId().equals(predecessor.run().id())
                            || !lineage.sourceRunId().equals(predecessor.previousRunId())) throw conversationUnavailable();
                    // A retry/resume can inherit display text, but must not impersonate a direct follow-up.
                    boolean direct = predecessor.run().id().equals(runId);
                    return new ConversationContext(runId, lineage.userPrompt(), direct ? lineage.sourceRunId() : null,
                            direct ? lineage.contextSha256() : null);
                }
                if (predecessor.previousRunId() == null)
                    return new ConversationContext(runId, attempt.prompt(), null, null);
                predecessor = executionStore.findRun(predecessor.previousRunId()).orElseThrow(RemoteAccessService::conversationUnavailable);
                if (!predecessor.run().sessionId().equals(attempt.run().sessionId())
                        || !predecessor.prompt().equals(attempt.prompt())) throw conversationUnavailable();
                // Matching the session above also binds every inspected predecessor to the original project scope.
            }
            throw conversationUnavailable();
        }
    }

    private static RemoteAccessException conversationUnavailable() {
        return new RemoteAccessException(409, "REMOTE_CONVERSATION_CONTEXT_UNAVAILABLE",
                "The conversation lineage could not be verified; inspect the task history through the local controls");
    }

    /** An explicit per-device invitation capability, never an implicit OPERATOR role upgrade. */
    public TaskReceipt startTask(String credential, UUID sessionId, String prompt, UUID requestId) {
        synchronized (gate) {
            Device device = authenticated(credential);
            requireTaskCreator(device, sessionId);
            Session owner = scopedSession(device, sessionId);
            requireTaskTarget(owner);
            String key = taskKey(device, requestId);
            return audited(device, AuditAction.RUN_START, sessionId, () -> {
                ManagedRun attempt = executions.startRunInAuthorizedWorkspace(sessionId, prompt, key);
                return receipt(requestId, "start", sessionId, attempt);
            });
        }
    }

    public ExecutionService.FollowUpContext followUpContext(String credential, UUID sourceRunId) {
        synchronized (gate) {
            Device device = authenticated(credential);
            requireTaskCreator(device, sourceRunId);
            ManagedRun source = scopedRun(device, sourceRunId);
            requireTaskTarget(scopedSession(device, source.run().sessionId()));
            return executions.followUpContext(sourceRunId);
        }
    }

    /** Follow-up keeps the source runtime binding; the device cannot select another model/profile. */
    public TaskReceipt followUpTask(String credential, UUID sourceRunId, String prompt,
                                   String contextSha256, UUID requestId) {
        synchronized (gate) {
            Device device = authenticated(credential);
            requireTaskCreator(device, sourceRunId);
            ManagedRun source = scopedRun(device, sourceRunId);
            Session owner = scopedSession(device, source.run().sessionId());
            requireTaskTarget(owner);
            String key = taskKey(device, requestId);
            return audited(device, AuditAction.RUN_FOLLOW_UP, sourceRunId, () -> {
                var result = executions.followUp(sourceRunId, owner.runtimeId(), prompt, contextSha256, key);
                return receipt(requestId, "follow-up", sourceRunId, result.attempt());
            });
        }
    }

    /** No runtime call, admission or write replay occurs here, including when a receipt is absent. */
    public TaskReceipt taskReceipt(String credential, String operation, UUID targetId, UUID requestId) {
        if (operation == null || !java.util.Set.of("start", "follow-up").contains(operation))
            throw new IllegalArgumentException("Choose start or follow-up receipt lookup");
        synchronized (gate) {
            Device device = authenticated(credential);
            requireTaskCreator(device, targetId);
            if (operation.equals("start")) scopedSession(device, targetId);
            else scopedRun(device, targetId);
            var retained = store.findAccessTaskSubmission(operation, targetId, taskKey(device, requestId));
            if (retained.isEmpty()) return new TaskReceipt(requestId, operation, targetId, false, null, null, null, null);
            // A stored receipt is not a cached permission to inspect an unrelated resource.
            ManagedRun attempt = scopedRun(device, retained.get().run().id());
            return receipt(requestId, operation, targetId, attempt);
        }
    }

    private TaskReceipt receipt(UUID requestId, String operation, UUID targetId, ManagedRun attempt) {
        var lineage = operation.equals("follow-up") ? executionStore.findFollowUp(attempt.run().id()).orElseThrow() : null;
        return new TaskReceipt(requestId, operation, targetId, true, attempt,
                executions.session(attempt.run().sessionId()), lineage == null ? attempt.prompt() : lineage.userPrompt(),
                lineage == null ? null : lineage.contextSha256());
    }

    private void requireTaskTarget(Session owner) {
        if ("engineering".equals(owner.runtimeId()))
            throw new RemoteAccessException(409, "REMOTE_ENGINEERING_MUTATION_UNSUPPORTED",
                    "Review and submit engineering operations through the local engineering controls");
        if (executionStore.workflowOwnsSession(owner.id()) || executionStore.hasActiveWorkflow(owner.projectId()))
            throw new RemoteAccessException(409, "REMOTE_WORKFLOW_SUBMISSION_UNSUPPORTED",
                    "Use the local workflow controls for a workflow-owned session or active workflow");
        try { executions.inspectWorkspace(owner.projectId(), path -> true); }
        catch (WorkspaceAuthorizationException unavailable) {
            throw new RemoteAccessException(403, "REMOTE_WORKSPACE_AUTHORIZATION_REQUIRED",
                    "The local operator must authorize the current project workspace before remote submission");
        }
    }

    private static String taskKey(Device device, UUID requestId) {
        return "remote:" + device.id() + ":" + Objects.requireNonNull(requestId, "requestId");
    }

    public EventPage events(String credential, UUID runId, long after, int limit) {
        page(limit, after);
        synchronized (gate) {
            scopedRun(authenticated(credential), runId);
            return executions.events(runId, after, limit);
        }
    }

    public List<Approval> approvals(String credential, UUID runId) {
        synchronized (gate) {
            scopedRun(authenticated(credential), runId);
            return executions.approvals(runId);
        }
    }

    public Approval decide(String credential, UUID approvalId, boolean approved) {
        synchronized (gate) {
            Device device = authenticated(credential);
            requireOperator(device, approvalId);
            Approval approval = executionStore.findApproval(Objects.requireNonNull(approvalId))
                    .orElseThrow(RemoteAccessService::unavailable);
            requireLocalEngineeringMutation(scopedRun(device, approval.runId()));
            return audited(device, approved ? AuditAction.APPROVAL_ALLOW : AuditAction.APPROVAL_DENY,
                    approvalId, () -> executions.decide(approvalId, approved));
        }
    }

    public ManagedRun cancel(String credential, UUID runId) {
        synchronized (gate) {
            Device device = authenticated(credential);
            requireOperator(device, runId);
            requireLocalEngineeringMutation(scopedRun(device, runId));
            if (executionStore.workflowForRun(runId).isPresent()) {
                throw new RemoteAccessException(409, "REMOTE_WORKFLOW_CANCEL_UNSUPPORTED",
                        "Cancel workflow tasks through the local workflow controls");
            }
            return audited(device, AuditAction.RUN_CANCEL, runId, () -> executions.cancel(runId));
        }
    }

    public List<RunArtifact> artifacts(String credential, UUID runId) {
        synchronized (gate) {
            scopedRun(authenticated(credential), runId);
            return executions.artifacts(runId);
        }
    }

    /** M9 human roles do not acquire M10 command, Git or deployment authority. */
    private void requireLocalEngineeringMutation(ManagedRun run) {
        if ("engineering".equals(executions.session(run.run().sessionId()).runtimeId())) {
            throw new RemoteAccessException(409, "REMOTE_ENGINEERING_MUTATION_UNSUPPORTED",
                    "Review and control engineering operations through the local engineering controls");
        }
    }

    public String artifactContent(String credential, UUID runId, UUID artifactId) {
        synchronized (gate) {
            scopedRun(authenticated(credential), runId);
            return executions.artifactContent(runId, Objects.requireNonNull(artifactId));
        }
    }

    private Device authenticated(String credential) {
        if (!validSecret(credential)) throw sessionUnavailable();
        return store.authenticateAccess(digest(SESSION_DOMAIN, credential), clock.instant())
                .orElseThrow(RemoteAccessService::sessionUnavailable);
    }

    private Session scopedSession(Device device, UUID id) {
        Session session = executionStore.findSession(Objects.requireNonNull(id))
                .orElseThrow(RemoteAccessService::unavailable);
        requireProject(device, session.projectId());
        return session;
    }

    private ManagedRun scopedRun(Device device, UUID id) {
        ManagedRun run = executionStore.findRun(Objects.requireNonNull(id))
                .orElseThrow(RemoteAccessService::unavailable);
        scopedSession(device, run.run().sessionId());
        return run;
    }

    private void requireProject(Device device, UUID id) {
        if (id == null || !device.projectIds().contains(id)) {
            denied(device, id);
            throw unavailable();
        }
    }

    private void requireOperator(Device device, UUID resourceId) {
        if (device.role() != Role.OPERATOR) {
            denied(device, resourceId);
            throw new RemoteAccessException(403, "REMOTE_ROLE_FORBIDDEN", "This device has read-only project access");
        }
    }

    private void requireTaskCreator(Device device, UUID resourceId) {
        requireOperator(device, resourceId);
        if (!device.allowTaskCreation()) {
            denied(device, resourceId);
            throw new RemoteAccessException(403, "REMOTE_TASK_CREATION_FORBIDDEN",
                    "This device invitation does not allow new tasks or conversation follow-up");
        }
    }

    private void denied(Device device, UUID resourceId) {
        UUID auditId = UUID.randomUUID();
        Instant now = clock.instant();
        store.beginAccessAudit(auditId, device.id(), AuditAction.ACCESS_DENIED, resourceId, now);
        store.finishAccessAudit(auditId, AuditOutcome.DENIED, now);
    }

    private <T> T audited(Device device, AuditAction action, UUID resourceId, Supplier<T> operation) {
        UUID auditId = UUID.randomUUID();
        store.beginAccessAudit(auditId, device.id(), action, resourceId, clock.instant());
        T result;
        try {
            result = operation.get();
        } catch (RuntimeException failure) {
            try { store.finishAccessAudit(auditId, AuditOutcome.UNCONFIRMED, clock.instant()); }
            catch (RuntimeException auditFailure) { failure.addSuppressed(auditFailure); }
            throw failure;
        }
        // If this write fails, the durable REQUESTED record conservatively remains unresolved.
        // A process loss between the action and this outcome never invents a successful result.
        store.finishAccessAudit(auditId, AuditOutcome.SUCCEEDED, clock.instant());
        return result;
    }

    private String secret() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static boolean validSecret(String value) {
        if (value == null || value.length() != 43 || !value.matches("[A-Za-z0-9_-]{43}")) return false;
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(value);
            return bytes.length == 32 && Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).equals(value);
        } catch (IllegalArgumentException invalid) { return false; }
    }

    private static String digest(String domain, String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(domain.getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("SHA-256 unavailable", impossible); }
    }

    private static String name(String value) {
        if (value == null || value.isBlank() || value.length() > 120) {
            throw new IllegalArgumentException("Device name must be a nonblank string of at most 120 characters");
        }
        for (int index = 0; index < value.length(); index++) {
            char c = value.charAt(index);
            if (Character.isISOControl(c) || Character.isLowSurrogate(c)) {
                throw new IllegalArgumentException("Device name contains an invalid character");
            }
            if (Character.isHighSurrogate(c)
                    && (++index >= value.length() || !Character.isLowSurrogate(value.charAt(index)))) {
                throw new IllegalArgumentException("Device name contains invalid Unicode");
            }
        }
        return value;
    }

    private static void page(int limit, long offset) {
        if (limit < 1 || limit > 1000 || offset < 0) {
            throw new IllegalArgumentException("limit must be 1..1000 and offset/after must be nonnegative");
        }
    }

    public static RemoteAccessException sessionUnavailable() {
        return new RemoteAccessException(401, "REMOTE_SESSION_REQUIRED", "The remote session is unavailable; pair this device again");
    }

    public static RemoteAccessException pairingUnavailable() {
        return new RemoteAccessException(401, "REMOTE_PAIRING_UNAVAILABLE", "The pairing invitation is unavailable");
    }

    private static RemoteAccessException unavailable() {
        return new RemoteAccessException(404, "REMOTE_RESOURCE_NOT_FOUND", "The supervised resource is unavailable");
    }
}
