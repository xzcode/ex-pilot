package io.execvori.domain;

import java.time.Instant;
import java.util.UUID;

/** Metadata for bounded retained text evidence. Content is retrieved through its event identity. */
public record RunArtifact(UUID id, UUID runId, String name, String mediaType, long byteCount,
                          String sha256, boolean truncated, String provenance, Instant createdAt) { }
