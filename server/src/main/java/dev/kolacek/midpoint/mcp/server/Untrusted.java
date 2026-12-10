package dev.kolacek.midpoint.mcp.server;

/** Length limit for text that comes from midPoint (security rule 4). */
final class Untrusted {

    static final int MAX_CODE_POINTS = 256;

    /** For error messages, which carry the connector's error after a long prefix. */
    static final int MAX_MESSAGE_CODE_POINTS = 1000;

    private Untrusted() {}

    /** {@code value} cut to {@value #MAX_CODE_POINTS} code points, with {@code …} appended when cut. */
    static String cap(String value) {
        return cap(value, MAX_CODE_POINTS);
    }

    /** {@code value} cut to {@value #MAX_MESSAGE_CODE_POINTS} code points, with {@code …} appended when cut. */
    static String capMessage(String value) {
        return cap(value, MAX_MESSAGE_CODE_POINTS);
    }

    private static String cap(String value, int max) {
        if (value == null || value.codePointCount(0, value.length()) <= max) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, max)) + "…";
    }
}
