package io.execvori.runtime.spi;

import java.util.Objects;

/** One provider request, scoped by the adapter to the current attempt/thread/turn. */
public record RuntimeApproval(String providerRequestId, String operation, String description) {
    public RuntimeApproval {
        Objects.requireNonNull(providerRequestId, "providerRequestId");
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(description, "description");
        if (providerRequestId.isBlank() || operation.isBlank() || description.isBlank()) {
            throw new IllegalArgumentException("Approval identity, operation and description are required");
        }
    }
}
