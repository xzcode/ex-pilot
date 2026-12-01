package io.execvori.runtime.spi;

/** Adapter factory. Closing a runtime closes its sessions and requests cancellation. */
public interface AgentRuntime extends AutoCloseable {
    RuntimeDescriptor descriptor();

    default RuntimeAvailability availability() {
        return new RuntimeAvailability(descriptor().id(), true, descriptor().version(), "Available");
    }

    RuntimeSession openSession(SessionRequest request);

    /** A local metadata view. Implementations must not start providers or contact a model/server. */
    default RuntimeContextView context(SessionRequest request) {
        return RuntimeContextView.unsupported(descriptor().id(), request.project().workspace().toString(),
                "This runtime does not expose repository instructions, skills or MCP configuration.");
    }

    default RuntimeSession resumeSession(SessionRequest request, String checkpoint) {
        throw new UnsupportedCapabilityException(descriptor().id(), RuntimeCapability.RESUME);
    }

    @Override
    void close();
}
