package io.execvori.runtime.spi;

/** The caller must expose missing capabilities instead of silently emulating them. */
public final class UnsupportedCapabilityException extends UnsupportedOperationException {
    private final String runtimeId;
    private final RuntimeCapability capability;

    public UnsupportedCapabilityException(String runtimeId, RuntimeCapability capability) {
        super("Runtime '" + runtimeId + "' does not support " + capability);
        this.runtimeId = runtimeId;
        this.capability = capability;
    }

    public String runtimeId() {
        return runtimeId;
    }

    public RuntimeCapability capability() {
        return capability;
    }
}
