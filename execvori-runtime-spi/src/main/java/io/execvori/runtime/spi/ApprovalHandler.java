package io.execvori.runtime.spi;

/** Blocks until the application records a one-time decision or cancellation. Default callers deny. */
@FunctionalInterface
public interface ApprovalHandler {
    boolean approve(RuntimeApproval request, CancellationToken cancellation);
}
