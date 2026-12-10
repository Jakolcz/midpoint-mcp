package dev.kolacek.midpoint.mcp.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import io.quarkiverse.mcp.server.McpProtocolVersion;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkus.test.junit.QuarkusTest;
import io.vertx.core.json.JsonObject;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@QuarkusTest
class PingToolTest {

    // 2025-11-25: stateful (initialize handshake, session). 2026-07-28: stateless (version sent with each request).
    @ParameterizedTest
    @ValueSource(strings = {"2025-11-25", "2026-07-28"})
    void pingOverStreamableHttp(String protocolVersion) {
        try (var client = McpAssured.newStreamableClient()
                .setProtocolVersion(McpProtocolVersion.from(protocolVersion))
                .build()
                .connect()) {
            client.when()
                    .toolsCall("ping", Map.of(), response -> {
                        assertFalse(response.isError());
                        var pong = new JsonObject().put("message", "pong");
                        assertEquals(pong, response.structuredContent());
                        assertEquals(
                                pong,
                                new JsonObject(response.firstContent().asText().text()));
                    })
                    .thenAssertResults();
        }
    }
}
