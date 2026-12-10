package dev.kolacek.midpoint.mcp.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkiverse.mcp.server.ToolCallException;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkus.test.junit.QuarkusTest;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** midPoint settings: missing ones don't stop the server, bad ones give an error that never echoes a secret. */
@QuarkusTest
class MidpointSettingsTest {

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

    private static MidpointConnection connection(String url, String caFile) {
        var connection = new MidpointConnection();
        connection.url = Optional.of(url);
        connection.username = Optional.of("jdoe");
        connection.password = Optional.of("password");
        connection.caFile = Optional.ofNullable(caFile);
        return connection;
    }

    @Test
    void anUnparseableUrlIsNotEchoed() {
        // The space makes it invalid; the JDK's own message would quote it, password included.
        var e = assertThrows(
                ToolCallException.class,
                () -> connection("https://jdoe:my secret@idm.example.com/midpoint", null)
                        .client());
        assertTrue(e.getMessage().contains("MIDPOINT_URL is not a valid URL"), e.getMessage());
        assertFalse(e.getMessage().contains("secret"), e.getMessage());
    }

    @Test
    void credentialsInTheUrlAreRefusedWithoutEchoingThem() {
        var e = assertThrows(
                ToolCallException.class,
                () -> connection("https://jdoe:secret@idm.example.com/midpoint", null)
                        .client());
        assertFalse(e.getMessage().contains("secret"), e.getMessage());
    }

    @Test
    void aBlankCaFileCountsAsNotSet() {
        var connection = connection("https://idm.example.com/midpoint", "   ");
        try {
            assertNotNull(connection.client());
        } finally {
            connection.close();
        }
    }
}
