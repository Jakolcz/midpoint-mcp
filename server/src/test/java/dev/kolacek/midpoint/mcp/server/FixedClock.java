package dev.kolacek.midpoint.mcp.server;

import jakarta.annotation.Priority;
import jakarta.enterprise.inject.Alternative;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

/** In tests, "now" is the day after the fixtures were recorded, so time windows keep covering them. */
@Alternative
@Priority(1)
@Singleton
public class FixedClock {

    static final Instant NOW = Instant.parse("2026-12-11T00:00:00Z");

    @Produces
    @Singleton
    Clock clock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }
}
