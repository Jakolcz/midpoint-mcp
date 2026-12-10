package dev.kolacek.midpoint.mcp.client;

import java.time.Instant;

/**
 * What midPoint last noticed about a resource's availability, without its configuration. Untrusted midPoint text; any
 * value but {@code oid} may be {@code null}.
 *
 * @param availabilityStatus {@code operationalState/lastAvailabilityStatus}: {@code up}, {@code down} or {@code broken}
 * @param availabilityMessage why midPoint set that status, often with the connector's error
 * @param administrativeStatus {@code operational} or {@code maintenance}, if an administrator set it
 */
public record ResourceState(
        String oid,
        String name,
        String availabilityStatus,
        String availabilityMessage,
        Instant availabilityTimestamp,
        String administrativeStatus) {}
