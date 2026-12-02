package io.execvori.control.store;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** A new session explicitly carrying a reviewed completed conversation, not provider-thread recovery. */
public record RunFollowUp(UUID childRunId, UUID sourceRunId, String contextSha256, String userPrompt, Instant createdAt) {
    public RunFollowUp {
        Objects.requireNonNull(childRunId); Objects.requireNonNull(sourceRunId); Objects.requireNonNull(createdAt);
        if (childRunId.equals(sourceRunId) || contextSha256 == null || !contextSha256.matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("Invalid conversation follow-up identity");
        if (userPrompt == null || userPrompt.isBlank() || userPrompt.length() > 16384)
            throw new IllegalArgumentException("Invalid conversation follow-up task");
    }
}
