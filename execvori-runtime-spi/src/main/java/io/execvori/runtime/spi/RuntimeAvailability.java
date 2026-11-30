package io.execvori.runtime.spi;

/** A local readiness probe, not a model request or guarantee of provider quota/network access. */
public record RuntimeAvailability(String id, boolean available, String version, String message) { }
