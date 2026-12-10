package dev.kolacek.midpoint.mcp.server;

/** Length limit for text that comes from midPoint (security rule 4). */
final class Untrusted {

    static final int MAX_CODE_POINTS = 256;

    private Untrusted() {}

    /** {@code value} cut to {@value #MAX_CODE_POINTS} code points, with {@code …} appended when cut. */
    static String cap(String value) {
        if (value == null || value.codePointCount(0, value.length()) <= MAX_CODE_POINTS) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, MAX_CODE_POINTS)) + "…";
    }
}
