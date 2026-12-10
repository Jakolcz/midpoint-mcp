# ADR 0001: Quarkus and the Quarkus MCP Server extension

Status: accepted (2026-12-10)

## Context

The server needs MCP over stdio and HTTP, OIDC, a REST client and container packaging. The team knows Quarkus.
The brief named Quarkus 4.0.x with Quarkus MCP Server 2.1.0, but those don't fit together: the extension's
compatibility table maps 2.1.x to Quarkus 3.x (3.40+) and 3.0.x to Quarkus 4.x, and the Quarkus 4.0.2 platform
BOM pins MCP Server 3.0.0.Alpha1.

## Decision

- Java 25, Quarkus 4.0.2, MCP Server 3.0.0.Alpha1, both through the Quarkus platform BOMs
  (`io.quarkus.platform:quarkus-bom` and `quarkus-mcp-server-bom`).
- Only the `server` module uses Quarkus. `midpoint-client` and `diagnostics` are plain Java, so the framework can be
  replaced without touching them.

## Consequences

- 3.0.0.Alpha1 changes only the Quarkus baseline relative to 2.1.0 (same MCP features: protocol 2026-07-28, configurable
  protocol versions), but its API may still change.
- Quarkus 4.0 is not LTS. Move to MCP Server 3.0.x final and Quarkus 4.2 LTS (planned end of March 2027) when they ship.
- No Quarkus 3→4 migration later (Jackson 3, Vert.x 5, removed OIDC properties), which matters most for M3.
- Fallback if the alpha blocks us: Quarkus 3.40 LTS with MCP Server 2.1.0.
