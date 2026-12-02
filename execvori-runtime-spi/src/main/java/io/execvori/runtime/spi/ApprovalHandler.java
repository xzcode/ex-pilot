package io.execvori.runtime.spi;

/** Blocks until the application records a one-time decision or cancellation. Default callers deny. */
@FunctionalInterface
public interface ApprovalHandler {
    boolean approve(RuntimeApproval request, CancellationToken cancellation);

    /** Existing host profiles authorize bounded local reads through their workspace grant.
     * Configured workbench profiles override this hook with their recorded permission policy. */
    default boolean authorizeRead(RuntimeApproval request, CancellationToken cancellation) { return true; }
}
