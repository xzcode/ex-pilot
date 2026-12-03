package io.execvori.control.store;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** A caller key is scoped to one action/target and permanently bound to its canonical input. */
public record IdempotencyRequest(String operation, UUID targetId, String key, String fingerprint) {
    public IdempotencyRequest {
        if (operation == null || !Set.of("start", "retry", "resume", "follow-up", "context-start").contains(operation)) {
            throw new IllegalArgumentException("Unknown idempotent action");
        }
        Objects.requireNonNull(targetId, "targetId");
        if (key == null || !key.matches("[A-Za-z0-9._:-]{1,128}")) {
            throw new IllegalArgumentException("Idempotency-Key must contain 1..128 ASCII letters, digits, '.', '_', ':' or '-'");
        }
        if (fingerprint == null || !fingerprint.matches("[a-f0-9]{64}")) {
            throw new IllegalArgumentException("Idempotency input fingerprint must be SHA-256");
        }
    }

    /** Null means the client deliberately did not supply an idempotency key. */
    public static IdempotencyRequest of(String operation, UUID targetId, String key, String... parts) {
        if (key == null) return null;
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            for (String part : parts) {
                // String.getBytes replaces lone surrogates with '?', which would bind distinct
                // malformed inputs to a valid request's key. Refuse malformed text before lookup.
                ByteBuffer encoded = StandardCharsets.UTF_8.newEncoder()
                        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                        .encode(CharBuffer.wrap(Objects.requireNonNull(part, "request part")));
                hash.update(ByteBuffer.allocate(Integer.BYTES).putInt(encoded.remaining()).array());
                hash.update(encoded);
            }
            return new IdempotencyRequest(operation, targetId, key, HexFormat.of().formatHex(hash.digest()));
        } catch (CharacterCodingException malformed) {
            throw new IllegalArgumentException("Idempotent request input must contain valid Unicode text");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }
}
