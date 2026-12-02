package io.execvori.control.teams;

import io.execvori.control.access.RemoteAccessProtocol.Role;
import io.execvori.domain.RunState;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Local deployment governance, not a new remote identity or payment protocol. */
public final class TeamProtocol {
    private TeamProtocol() { }
    public enum Status { ACTIVE, SUSPENDED }
    public enum UsageStatus { NOT_REPORTED, REPORTED, PARTIAL }

    public record Policy(List<String> allowedRuntimeIds, int maxActiveRuns,
                         boolean remoteOperatorAllowed, int maxSessionSeconds) {
        public Policy {
            if (allowedRuntimeIds == null || allowedRuntimeIds.isEmpty() || allowedRuntimeIds.size() > 32
                    || allowedRuntimeIds.stream().anyMatch(value -> value == null
                        || !(Set.of("stub", "codex", "claude-code", "opencode", "native-api", "remote", "engineering").contains(value)
                            || value.matches("workbench-[A-Za-z0-9-]{1,100}")))
                    || new HashSet<>(allowedRuntimeIds).size() != allowedRuntimeIds.size()
                    || maxActiveRuns < 0 || maxSessionSeconds < 60 || maxSessionSeconds > 604800) {
                throw new IllegalArgumentException("Invalid team policy: explicit runtimes, nonnegative concurrency and 60..604800 session seconds required");
            }
            allowedRuntimeIds = List.copyOf(allowedRuntimeIds);
        }
    }
    public record Team(UUID id, String name, long revision, Status status, Policy policy,
                       Instant createdAt, Instant updatedAt) { }
    public record Member(UUID id, UUID teamId, String name, Role role, List<UUID> projectIds,
                         Instant createdAt, Instant revokedAt) {
        public Member { projectIds = List.copyOf(projectIds); }
    }
    public record ProjectAssignment(UUID teamId, UUID projectId, Instant createdAt) { }
    public record WorkerAssignment(UUID teamId, UUID workerId, Instant createdAt) { }
    public record Change(Team team, int revokedInvitations, int revokedDevices) { }
    public record UsageRow(UUID runId, UUID projectId, String runtimeId, long policyRevision,
                           RunState state, Instant createdAt, Instant updatedAt, UsageStatus tokenStatus,
                           long usageEventCount, Long promptTokens, Long completionTokens, Long totalTokens) { }
    public record UsageReport(UUID teamId, Instant from, Instant to, Instant asOf,
                              long runCount, long reportedRunCount, long notReportedRunCount,
                              UsageStatus tokenStatus, Long promptTokens, Long completionTokens, Long totalTokens,
                              List<UsageRow> rows, int limit, long offset) {
        public UsageReport { rows = List.copyOf(rows); }
    }
    public record AuditEntry(long sequence, UUID id, UUID teamId, String action, UUID resourceId,
                             long revision, int revokedInvitations, int revokedDevices, Instant createdAt) { }

    public static String name(String value) {
        if (value == null || value.isBlank() || value.length() > 120 || value.indexOf('\0') >= 0
                || value.chars().anyMatch(c -> Character.isISOControl(c))) {
            throw new IllegalArgumentException("A team/member name must contain 1..120 printable characters");
        }
        return value.strip();
    }
    public static void revision(long value) {
        if (value < 1) throw new IllegalArgumentException("expectedRevision must be positive");
    }
    public static List<UUID> projectIds(List<UUID> values) {
        if (values == null || values.isEmpty() || values.size() > 100 || values.stream().anyMatch(Objects::isNull)
                || new HashSet<>(values).size() != values.size()) {
            throw new IllegalArgumentException("Members require 1..100 explicit, distinct project IDs");
        }
        return List.copyOf(values);
    }
    public static void page(int limit, long offset) {
        if (limit < 1 || limit > 1000 || offset < 0) throw new IllegalArgumentException("Invalid team page");
    }
}
