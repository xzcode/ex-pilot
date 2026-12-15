package io.execvori.runtime.spi;

/** Adapter factory. Closing a runtime closes its sessions and requests cancellation. */
public interface AgentRuntime extends AutoCloseable {
    RuntimeDescriptor descriptor();

    default RuntimeAvailability availability() {
        return new RuntimeAvailability(descriptor().id(), true, descriptor().version(), "Available");
    }

    RuntimeSession openSession(SessionRequest request);

    /**
     * Checks deterministic fresh-input limits before admission. This may inspect already-authorized
     * local context, but must not start a provider, process, MCP server or model request.
     * Dynamic provider catalogs and later conversation growth remain execution-time checks.
     */
    default void validatePrompt(SessionRequest request, String prompt) { }

    /** Checks the complete fresh image input, without contacting the model or starting tools. */
    default void validateImages(SessionRequest request, String prompt, java.util.List<RunImage> images) {
        if (!images.isEmpty() && !descriptor().capabilities().contains(RuntimeCapability.IMAGE_INPUT))
            throw new UnsupportedCapabilityException(descriptor().id(), RuntimeCapability.IMAGE_INPUT);
        RunImage.reviewedList(images);
        validatePrompt(request, prompt);
    }

    /** A local metadata view. Implementations must not start providers or contact a model/server. */
    default RuntimeContextView context(SessionRequest request) {
        return RuntimeContextView.unsupported(descriptor().id(), request.project().workspace().toString(),
                "This runtime does not expose repository instructions, skills or MCP configuration.");
    }

    default RuntimeSession resumeSession(SessionRequest request, String checkpoint) {
        throw new UnsupportedCapabilityException(descriptor().id(), RuntimeCapability.RESUME);
    }

    /** A recovery image must be explicitly rebound to the same immutable original images. */
    default RuntimeSession resumeSessionWithImages(SessionRequest request, String checkpoint, java.util.List<RunImage> images) {
        if (images.isEmpty()) return resumeSession(request, checkpoint);
        throw new UnsupportedCapabilityException(descriptor().id(), RuntimeCapability.IMAGE_INPUT);
    }

    @Override
    void close();
}
