package dev.kolacek.midpoint.mcp.server;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkus.test.common.WithTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Remote mode has no per-user login yet, so midPoint tools refuse to run there even when midPoint settings are present:
 * otherwise every HTTP client would act as the one configured midPoint user (security rule 2).
 */
@QuarkusTest
@TestProfile(RemoteModeTest.Remote.class)
@WithTestResource(FakeMidpointResource.class)
class RemoteModeTest {

    public static class Remote implements QuarkusTestProfile {
        @Override
        public String getConfigProfile() {
            return "remote";
        }
    }

    @Test
    void midpointToolsAreLocalOnlyUntilRemoteLoginExists() {
        FakeMidpointResource.midpoint.respondWithFixture("self", "4.11", "self.json");
        try (var client = McpAssured.newStreamableClient().build().connect()) {
            client.when()
                    .toolsCall("whoami", Map.of(), response -> {
                        assertTrue(response.isError());
                        assertTrue(response.firstContent().asText().text().contains("not available in remote mode"));
                    })
                    .toolsCall("ping", Map.of(), response -> assertFalse(response.isError()))
                    .thenAssertResults();
        }
        assertTrue(FakeMidpointResource.midpoint.requests().isEmpty(), "midPoint must not be called");
    }
}
