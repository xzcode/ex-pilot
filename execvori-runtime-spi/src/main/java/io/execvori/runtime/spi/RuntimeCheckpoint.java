package io.execvori.runtime.spi;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** An adapter-owned, credential-free recovery image. The control plane stores it opaquely. */
public record RuntimeCheckpoint(String format, String content, String summary) {
    public static final int MAX_CONTENT_BYTES = 4 * 1024 * 1024;

    public RuntimeCheckpoint {
        Objects.requireNonNull(format, "format");
        Objects.requireNonNull(content, "content");
        Objects.requireNonNull(summary, "summary");
        if (!format.matches("[A-Za-z0-9_.-]{1,64}") || content.isBlank()
                || content.getBytes(StandardCharsets.UTF_8).length > MAX_CONTENT_BYTES
                || summary.isBlank() || summary.length() > 1024) {
            throw new IllegalArgumentException("Invalid runtime checkpoint bounds");
        }
    }
}
