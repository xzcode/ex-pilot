package io.execvori.domain;

import java.time.Instant;
import java.util.UUID;

/** Retained until execution cleanup is confirmed; survives controller process loss. */
public record WorkspaceExecutionGuard(UUID runId, UUID projectId, String workspace, Instant acquiredAt) { }
