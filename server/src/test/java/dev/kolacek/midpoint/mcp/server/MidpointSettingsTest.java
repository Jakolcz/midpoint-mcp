package dev.kolacek.midpoint.mcp.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkus.test.junit.QuarkusTest;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Without midPoint settings the server still starts, and midPoint tools say what is missing. */
@QuarkusTest
class NotConfiguredTest {

    @Test
    void midpointToolsNameTheMissingSettings() {
        try (var client = McpAssured.newStreamableClient().build().connect()) {
            client.when()
                    .toolsCall("whoami", Map.of(), response -> {
                        assertTrue(response.isError());
                        assertEquals(
                                "The midPoint connection is not configured: set MIDPOINT_URL, MIDPOINT_USERNAME,"
                                        + " MIDPOINT_PASSWORD.",
                                response.firstContent().asText().text());
                    })
                    .thenAssertResults();
        }
    }
}
