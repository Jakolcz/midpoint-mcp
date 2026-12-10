package dev.kolacek.midpoint.mcp.client;

/**
 * A midPoint user, reduced to the fields this project uses. The values are midPoint text and therefore untrusted; any
 * may be {@code null}.
 *
 * @param effectiveStatus {@code activation/effectiveStatus}, e.g. {@code enabled}, {@code disabled}, {@code archived}
 */
public record MidpointUser(String oid, String name, String fullName, String emailAddress, String effectiveStatus) {}
