package io.execvori.control.remote;

import io.execvori.domain.RunState;
import io.execvori.runtime.spi.EventPayload;
import io.execvori.runtime.spi.EventType;
import io.execvori.runtime.spi.RuntimeApproval;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Explicit worker protocol. No remote PID or arbitrary control-plane event crosses this boundary. */
public final class RemoteProtocol {
    private RemoteProtocol() { }
    public enum LeaseState { OFFERED, ACTIVE, CANCELING, FINISHED, UNCERTAIN, RECONCILED }
    public enum FrameKind { EVENT, APPROVAL, FINISHED, UNCERTAIN }
    public record Enrollment(UUID id, String token, Instant expiresAt) { }
    public record Workspace(String id, String path, List<String> runtimes) {
        public Workspace {
            requireAlias(id); requireText(path, 4096, "workspace path");
            runtimes = List.copyOf(runtimes);
            if (runtimes.isEmpty() || runtimes.size() > 2 || runtimes.stream().distinct().count() != runtimes.size()
                    || !Set.of("stub", "native-api").containsAll(runtimes)) throw new IllegalArgumentException("Unsupported remote profiles");
        }
    }
    public record Worker(UUID id, String name, Instant createdAt, Instant lastSeenAt, Instant revokedAt,
                         UUID bootId, List<Workspace> workspaces) {
        public Worker { workspaces = List.copyOf(workspaces); }
    }
    public record Binding(UUID projectId, UUID workerId, String workspaceId, String runtimeId,
                          long revision, Instant createdAt) { }
    public record Lease(UUID id, UUID runId, UUID projectId, UUID workerId, UUID bootId,
                        String workspaceId, String runtimeId, long bindingRevision, long generation,
                        String prompt, LeaseState state, Instant createdAt, Instant expiresAt,
                        boolean cancelRequested, long lastSequence, long processedSequence, String problem) { }
    public record PollReply(Lease lease, int leaseSeconds) { }
    public record Decision(long frameSequence, String requestId, boolean approved) { }
    public record HeartbeatReply(LeaseState state, boolean cancelRequested, int leaseSeconds, List<Decision> decisions) {
        public HeartbeatReply { decisions = List.copyOf(decisions); }
    }
    public record FrameAck(long sequence, long lastSequence, LeaseState state) { }
    public record StoredFrame(Frame frame, Instant receivedAt) { }
    public record Frame(long sequence, FrameKind kind, EventType eventType, EventPayload payload,
                        RuntimeApproval approval, RunState result, String summary, boolean cleanupConfirmed) {
        public Frame {
            if (sequence < 1 || sequence > 20_000) throw new IllegalArgumentException("Invalid remote frame sequence");
            Objects.requireNonNull(kind, "kind");
            switch (kind) {
                case EVENT -> {
                    if (payload == null || eventType != allowedType(payload) || approval != null || result != null
                            || summary != null || cleanupConfirmed) throw new IllegalArgumentException("Invalid remote event frame");
                }
                case APPROVAL -> {
                    if (approval == null || payload != null || eventType != null || result != null || summary != null
                            || cleanupConfirmed) throw new IllegalArgumentException("Invalid remote approval frame");
                    requireText(approval.providerRequestId(), 192, "approval identity");
                    requireText(approval.operation(), 256, "approval operation");
                    requireText(approval.description(), 60_000, "approval description");
                }
                case FINISHED -> {
                    if (result == null || !result.isTerminal() || payload != null || eventType != null || approval != null)
                        throw new IllegalArgumentException("Invalid remote completion frame");
                    requireText(summary, 8192, "completion summary");
                }
                case UNCERTAIN -> {
                    if (result != null || payload != null || eventType != null || approval != null || cleanupConfirmed)
                        throw new IllegalArgumentException("Invalid remote uncertainty frame");
                    requireText(summary, 8192, "uncertainty summary");
                }
            }
        }
        public static Frame event(long sequence, EventPayload payload) {
            return new Frame(sequence, FrameKind.EVENT, allowedType(payload), payload, null, null, null, false);
        }
        public static Frame approval(long sequence, RuntimeApproval approval) {
            return new Frame(sequence, FrameKind.APPROVAL, null, null, approval, null, null, false);
        }
        public static Frame finished(long sequence, RunState state, String summary, boolean cleanupConfirmed) {
            return new Frame(sequence, FrameKind.FINISHED, null, null, null, state, summary, cleanupConfirmed);
        }
        public static Frame uncertain(long sequence, String reason) {
            return new Frame(sequence, FrameKind.UNCERTAIN, null, null, null, null, reason, false);
        }
    }
    public static EventType allowedType(EventPayload payload) {
        return switch (payload) {
            case EventPayload.TextDelta ignored -> EventType.TEXT_DELTA;
            case EventPayload.ToolUpdated ignored -> EventType.TOOL_UPDATED;
            case EventPayload.Artifact ignored -> EventType.ARTIFACT;
            case EventPayload.ModelUsage ignored -> EventType.MODEL_USAGE;
            default -> throw new IllegalArgumentException("This event is not permitted in the worker protocol");
        };
    }
    public static void requireAlias(String value) {
        if (value == null || !value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}"))
            throw new IllegalArgumentException("Invalid remote workspace alias");
    }
    public static void requireText(String value, int max, String field) {
        if (value == null || value.isBlank() || value.length() > max || value.indexOf('\0') >= 0)
            throw new IllegalArgumentException("Invalid " + field);
    }
}
