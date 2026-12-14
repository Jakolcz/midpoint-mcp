package dev.kolacek.midpoint.mcp.server;

import dev.kolacek.midpoint.mcp.client.FakeMidpoint;
import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import java.util.Map;

/**
 * Starts a {@link FakeMidpoint} and points the server at it as the seeded user {@code mcp.reader}, or with the init arg
 * {@code remote=true} without a user, as remote mode needs.
 */
public class FakeMidpointResource implements QuarkusTestResourceLifecycleManager {

    static final String USERNAME = "mcp.reader";
    static final String PASSWORD = "McpDev.2026";

    static FakeMidpoint midpoint;

    private boolean remote;

    @Override
    public void init(Map<String, String> initArgs) {
        remote = Boolean.parseBoolean(initArgs.get("remote"));
    }

    @Override
    public Map<String, String> start() {
        midpoint = new FakeMidpoint();
        String url = midpoint.baseUrl().toString();
        return remote
                ? Map.of("midpoint.url", url)
                : Map.of("midpoint.url", url, "midpoint.username", USERNAME, "midpoint.password", PASSWORD);
    }

    @Override
    public void stop() {
        if (midpoint != null) {
            midpoint.close();
        }
    }
}
