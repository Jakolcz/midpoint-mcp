package dev.kolacek.midpoint.mcp.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import io.quarkiverse.mcp.server.test.McpAssured;
import io.vertx.core.json.JsonObject;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Runs the packaged jar in local mode, the way an assistant starts it. Any non-MCP output on stdout breaks the client. */
class PingStdioIT {

    @Test
    void pingOverStdio() {
        // Same JVM as the build, not whatever "java" is on PATH.
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        try (var client = McpAssured.newStdioClient()
                .setCommand(java, "-jar", "target/quarkus-app/quarkus-run.jar")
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
