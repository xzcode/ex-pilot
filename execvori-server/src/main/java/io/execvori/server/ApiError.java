package io.execvori.server;

/** Stable error envelope; never includes stack traces or request contents. */
public record ApiError(String code, String message) {}
