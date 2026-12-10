package dev.kolacek.midpoint.mcp.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.kolacek.midpoint.mcp.client.FakeMidpoint;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.vertx.core.json.JsonObject;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * The packaged jar in local mode, configured through environment variables as an MCP client would start it. The test
 * client stops reading stdout at the first line that isn't JSON, so the audit line, written before the response, can't
 * have gone to stdout if the call succeeds.
 */
class UserToolsStdioIT {

    @Test
    void whoamiOverStdioWritesTheAuditLineToStderr() throws InterruptedException {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        try (var midpoint = new FakeMidpoint().respondWithFixture("self", "4.11", "self.json");
                var client = McpAssured.newStdioClient()
                        .setCommand(java, "-jar", "target/quarkus-app/quarkus-run.jar")
                        .setEnvironment(Map.of(
                                "MIDPOINT_URL", midpoint.baseUrl().toString(),
                                "MIDPOINT_USERNAME", "mcp.reader",
                                "MIDPOINT_PASSWORD", "McpDev.2026"))
                        .build()
                        .connect()) {
            client.when()
                    .toolsCall("whoami", Map.of(), response -> {
                        assertFalse(response.isError());
                        assertEquals("mcp.reader", ((JsonObject) response.structuredContent()).getString("name"));
                    })
                    .thenAssertResults();

            List<String> stderr = waitFor(
                    client::stderrLines,
                    lines -> lines.stream()
                            .anyMatch(l -> l.contains("tool=whoami user=mcp.reader") && l.contains("outcome=ok")));
            assertTrue(stderr.stream().noneMatch(l -> l.contains("McpDev.2026")), "no password in the log");
        }
    }

    /** Turning the HTTP listener on without the remote profile must not open a way around the remote-mode guard. */
    @Test
    void midpointToolsRefuseWhenHttpIsOnOutsideRemoteMode() {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        try (var midpoint = new FakeMidpoint().respondWithFixture("self", "4.11", "self.json");
                var client = McpAssured.newStdioClient()
                        .setCommand(
                                java,
                                "-Dquarkus.http.host-enabled=true",
                                "-Dquarkus.http.port=0",
                                "-jar",
                                "target/quarkus-app/quarkus-run.jar")
                        .setEnvironment(Map.of(
                                "MIDPOINT_URL", midpoint.baseUrl().toString(),
                                "MIDPOINT_USERNAME", "mcp.reader",
                                "MIDPOINT_PASSWORD", "McpDev.2026"))
                        .build()
                        .connect()) {
            client.when()
                    .toolsCall("whoami", Map.of(), response -> {
                        assertTrue(response.isError());
                        assertTrue(response.firstContent().asText().text().contains("not available"));
                    })
                    .thenAssertResults();
            assertTrue(midpoint.requests().isEmpty(), "midPoint must not be called");
        }
    }

    // stderr is read on another thread, so the line may arrive just after the response.
    private static List<String> waitFor(Supplier<List<String>> lines, Predicate<List<String>> done)
            throws InterruptedException {
        for (int i = 0; i < 100 && !done.test(lines.get()); i++) {
            Thread.sleep(50);
        }
        assertTrue(done.test(lines.get()), "audit line not on stderr: " + lines.get());
        return lines.get();
    }
}
