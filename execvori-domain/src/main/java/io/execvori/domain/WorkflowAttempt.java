package io.execvori.domain;

import java.time.Instant;
import java.util.UUID;

/** Append-only node ownership. A new attempt never rewrites its predecessor's execution history. */
public record WorkflowAttempt(String nodeKey, int ordinal, UUID runId, UUID sessionId, UUID projectId,
                              String runtimeId, String workspace, String branch, String baseCommit,
                              UUID sourceRunId, String reason, Instant createdAt, boolean current,
                              RunState runState) { }
