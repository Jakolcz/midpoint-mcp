package dev.kolacek.midpoint.mcp.client;

/**
 * A midPoint call failed. The message is written by this module and never contains midPoint's response body, which can
 * hold HTML pages or stack traces (see docs/midpoint-notes.md).
 */
public final class MidpointException extends RuntimeException {

    public enum Kind {
        /** HTTP 401: wrong credentials or unknown user. */
        UNAUTHORIZED,
        /** HTTP 403: the user lacks a midPoint authorization for this call. */
        FORBIDDEN,
        /** HTTP 404. */
        NOT_FOUND,
        /** HTTP 5xx. */
        SERVER_ERROR,
        /** Any other status, or a body this module can't read. */
        UNEXPECTED_RESPONSE,
        /** No answer: connection refused, DNS failure, timeout. */
        UNREACHABLE,
        /** TLS handshake failed, typically an untrusted certificate (see {@link MidpointConfig#caFile()}). */
        TLS
    }

    private final Kind kind;

    MidpointException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
