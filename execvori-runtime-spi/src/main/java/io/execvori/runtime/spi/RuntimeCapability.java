package io.execvori.runtime.spi;

/** Capabilities must be advertised only when the adapter implements them. */
public enum RuntimeCapability {
    STREAMING_TEXT, CANCELLATION, RESUME, APPROVALS, TOOL_EVENTS, WORKSPACE_EXECUTION
}
