package dev.kolacek.midpoint.mcp.server;

import dev.kolacek.midpoint.mcp.client.FakeMidpoint;
import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import java.util.Map;

/** Starts a {@link FakeMidpoint} and points the server at it as the seeded user {@code mcp.reader}. */
public class FakeMidpointResource implements QuarkusTestResourceLifecycleManager {

    static final String USERNAME = "mcp.reader";
    static final String PASSWORD = "McpDev.2026";

    static FakeMidpoint midpoint;

    @Override
    public Map<String, String> start() {
        midpoint = new FakeMidpoint();
        return Map.of(
                "midpoint.url", midpoint.baseUrl().toString(),
                "midpoint.username", USERNAME,
                "midpoint.password", PASSWORD);
    }

    @Override
    public void stop() {
        if (midpoint != null) {
            midpoint.close();
        }
    }
}
