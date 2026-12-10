# ADR 0003: One application for stdio and HTTP

Status: accepted (2026-12-10)

## Context

MCP defines two standard transports. **stdio**: the assistant starts the server as a child process and exchanges JSON-RPC
messages over stdin/stdout, so nothing else may reach stdout. **Streamable HTTP**: the server is a web endpoint that many
clients call. We need stdio for local mode (user's own midPoint credentials) and HTTP for remote mode (company-hosted,
OIDC login).

Checked in the MCP Server 3.0.0.Alpha1 sources: `quarkus.mcp.server.stdio.enabled` is runtime config;
`quarkus.mcp.server.http.enabled` is build-time.

## Decision

One `server` artifact contains both transports and picks the mode at startup:

| Mode | How | stdio | HTTP listener |
|---|---|---|---|
| Local | default config | on | off (`quarkus.http.host-enabled=false`) |
| Remote | `-Dquarkus.profile=remote` | off | on, `/mcp` |

## Consequences

- One build, one test suite, one image later. No second launcher module.
- Local mode opens no TCP port, so several assistant sessions can run side by side and nothing is exposed on the network.
- With stdio on, the extension sends console logging to stderr and replaces `System.out` with a null stream.
  `PingStdioIT` runs the packaged jar over stdio, so stray stdout output fails the build.
- The HTTP routes are compiled in even for local mode; they are unreachable without a listener.
