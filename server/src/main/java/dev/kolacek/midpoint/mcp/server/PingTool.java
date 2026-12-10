package dev.kolacek.midpoint.mcp.server;

import io.quarkiverse.mcp.server.Tool;

public class PingTool {

    public record Pong(String message) {}

    @Tool(
            description = "Checks that the midPoint MCP server is running. Does not contact midPoint.",
            structuredContent = true,
            annotations = @Tool.Annotations(readOnlyHint = true, destructiveHint = false, openWorldHint = false))
    Pong ping() {
        return new Pong("pong");
    }
}
