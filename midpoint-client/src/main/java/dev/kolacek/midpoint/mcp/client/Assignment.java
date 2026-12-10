package dev.kolacek.midpoint.mcp.client;

import java.time.Instant;

/**
 * One of a user's direct assignments: either of a role, org, service or archetype ({@code target}), or of a resource
 * object type ({@code resource}, {@code kind}, {@code intent}, a construction). Untrusted midPoint text; any value may be
 * {@code null}.
 *
 * @param effectiveStatus the assignment's {@code activation/effectiveStatus}, e.g. {@code enabled}
 */
public record Assignment(
        ObjectRef target,
        ObjectRef resource,
        String kind,
        String intent,
        String effectiveStatus,
        Instant validFrom,
        Instant validTo) {}
