package io.execvori.control.store;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Immutable original-byte staging in the local execution store. No runtime consumes these records yet. */
public interface AttachmentStore {
    record Reference(UUID id, String sha256) {
        public Reference {
            Objects.requireNonNull(id, "attachment id");
            if (sha256 == null || !sha256.matches("[a-f0-9]{64}"))
                throw new IllegalArgumentException("A reviewed attachment SHA-256 is required");
        }
    }

    static List<Reference> validateReferences(List<Reference> references) {
        List<Reference> copy = List.copyOf(references);
        if (copy.size() > io.execvori.runtime.spi.RunImage.MAX_COUNT)
            throw new IllegalArgumentException("At most four images can be selected");
        if (copy.stream().map(Reference::id).distinct().count() != copy.size())
            throw new IllegalArgumentException("An attachment cannot be selected twice");
        return copy;
    }

    record Metadata(UUID sessionId, UUID id, String name, String declaredMediaType,
                    String sha256, long sizeBytes, Instant createdAt) { }

    record Content(Metadata metadata, byte[] bytes) {
        public Content {
            Objects.requireNonNull(metadata, "metadata");
            bytes = Objects.requireNonNull(bytes, "bytes").clone();
        }
        @Override public byte[] bytes() { return bytes.clone(); }
    }

    record Limits(int maxFileBytes, long maxSessionBytes, long maxTotalBytes, int maxSessionCount) {
        public Limits {
            if (maxFileBytes < 1 || maxFileBytes > 32 * 1024 * 1024
                    || maxSessionBytes < maxFileBytes || maxTotalBytes < maxSessionBytes || maxSessionCount < 1)
                throw new IllegalArgumentException("Invalid attachment storage limits (file limit must be 1..33554432 bytes)");
        }
    }

    Metadata stageAttachment(UUID sessionId, UUID id, String name, String declaredMediaType,
                             String expectedSha256, byte[] content, Instant now, Limits limits);
    List<Metadata> listAttachments(UUID sessionId, int limit, long offset);
    Content readAttachment(UUID sessionId, UUID id);
    void deleteStagedAttachment(UUID sessionId, UUID id);

    /** Attempt, ordered references and idempotency receipt commit together. */
    io.execvori.domain.ManagedRun createImageRun(io.execvori.domain.ManagedRun run, IdempotencyRequest request, List<Reference> references);
    List<Metadata> runAttachments(UUID runId);
    List<io.execvori.runtime.spi.RunImage> reviewImages(UUID sessionId, List<Reference> references);
    List<io.execvori.runtime.spi.RunImage> runImages(UUID runId);

    static void validateName(String name) {
        if (name == null || name.isBlank() || name.length() > 255 || name.equals(".") || name.equals("..")
                || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0
                || name.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT))
            throw new IllegalArgumentException("Provide a display filename without paths or control characters");
    }

    static void validateMediaType(String mediaType) {
        // Metadata is an untrusted declaration. It is never used as a response content type or provider input.
        if (mediaType == null || mediaType.length() > 127 || !mediaType.matches("[a-z0-9][a-z0-9!#$&^_.+-]*/[a-z0-9][a-z0-9!#$&^_.+-]*"))
            throw new IllegalArgumentException("Provide a simple lowercase media type without parameters");
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
