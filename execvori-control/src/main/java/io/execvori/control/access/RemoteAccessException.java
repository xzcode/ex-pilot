package io.execvori.control.access;

/** Safe transport-facing authentication/authorization failure without resource details. */
public final class RemoteAccessException extends RuntimeException {
    private final int status;
    private final String code;

    public RemoteAccessException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public int status() { return status; }
    public String code() { return code; }
}
