package io.execvori.runtime.spi;

import java.util.Objects;

/** One provider request, scoped by the adapter to the current attempt/thread/turn. */
public record RuntimeApproval(String providerRequestId, String operation, String description,
                              String toolName, String resource, boolean localRead) {
    public RuntimeApproval(String providerRequestId, String operation, String description) {
        this(providerRequestId, operation, description, "", "", false);
    }
    public RuntimeApproval {
        Objects.requireNonNull(providerRequestId, "providerRequestId");
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(toolName, "toolName");
        Objects.requireNonNull(resource, "resource");
        if (providerRequestId.isBlank() || operation.isBlank() || description.isBlank()) {
            throw new IllegalArgumentException("Approval identity, operation and description are required");
        }
        if (localRead && (!operation.equals("localRead")
                || !java.util.Set.of("read_file", "list_files", "load_skill").contains(toolName)
                || resource.isBlank() || resource.length() > 4096 || resource.indexOf('\0') >= 0)) {
            throw new IllegalArgumentException("Invalid local read approval context");
        }
    }
}
