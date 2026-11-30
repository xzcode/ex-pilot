package io.execvori.runtime.spi;

import java.util.Objects;
import java.util.Set;

public record RuntimeDescriptor(String id, String name, String version, Set<RuntimeCapability> capabilities) {
    public RuntimeDescriptor {
        if (id == null || id.isBlank() || name == null || name.isBlank()
                || version == null || version.isBlank()) {
            throw new IllegalArgumentException("Runtime id, name and version must not be blank");
        }
        capabilities = Set.copyOf(Objects.requireNonNull(capabilities, "capabilities"));
    }

    public void requireCapability(RuntimeCapability capability) {
        Objects.requireNonNull(capability, "capability");
        if (!capabilities.contains(capability)) {
            throw new UnsupportedCapabilityException(id, capability);
        }
    }
}
