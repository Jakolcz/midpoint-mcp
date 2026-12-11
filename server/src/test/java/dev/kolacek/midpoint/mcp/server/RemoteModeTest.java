package dev.kolacek.midpoint.mcp.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkus.test.common.WithTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;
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
        String user = "7d3c6e2a-4b1f-4c8e-9a10-000000000107";
        Map<String, Map<String, Object>> tools = Map.of(
                "whoami", Map.of(),
                "find_user", Map.of("query", "ldap"),
                "get_user_access", Map.of("userOid", user),
                "list_user_accounts", Map.of("userOid", user),
                "list_provisioning_errors", Map.of(),
                "explain_provisioning_failure", Map.of("userOid", user));
        try (var client = McpAssured.newStreamableClient().build().connect()) {
            // Every tool but ping talks to midPoint, so every other tool must be in the list above.
            client.when()
                    .toolsList(page -> assertEquals(
                            new TreeSet<>(tools.keySet()),
                            page.tools().stream()
                                    .map(tool -> tool.name())
                                    .filter(name -> !name.equals("ping"))
                                    .collect(Collectors.toCollection(TreeSet::new))))
                    .thenAssertResults();
            var calls = client.when();
            tools.forEach((tool, args) -> calls.toolsCall(tool, args, response -> {
                assertTrue(response.isError(), tool);
                assertTrue(response.firstContent().asText().text().contains("not available"), tool);
            }));
            calls.toolsCall("ping", Map.of(), response -> assertFalse(response.isError()))
                    .thenAssertResults();
        }
        assertTrue(FakeMidpointResource.midpoint.requests().isEmpty(), "midPoint must not be called");
    }
}
