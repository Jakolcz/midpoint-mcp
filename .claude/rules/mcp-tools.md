---
paths:
  - "server/**"
---

# MCP tools and the server module

- Keep `server` thin: a tool method validates arguments, calls `diagnostics` or `midpoint-client`, and maps the result.
- Each tool: `@Tool` with a description written for the assistant, `structuredContent = true`, and
  `annotations = @Tool.Annotations(readOnlyHint = true, destructiveHint = false, ...)`. Tools never write to midPoint.
- Return a dedicated record per tool. Never return raw midPoint JSON, and leave out passwords, encrypted values,
  security answers and connector configuration secrets.
- Text that comes from midPoint (names, descriptions, error messages) is untrusted: put it in clearly named fields,
  cap its length, and never mix it into text the server writes as its own. Paginate every list with a limit.
- Run midPoint calls through `ToolCalls.run` (error mapping and the audit line), or `ToolCalls.runFor` for a call
  about one object, so the audit line names it even when midPoint refuses; cap midPoint text with `Untrusted.cap`. See
  `UserTools` and `ProvisioningTools`.
- Log exactly one line per tool call: user, tool, target OID, outcome. No tokens, passwords or bodies.
  Leave `quarkus.mcp.server.traffic-logging.enabled` at its default, `false`: it logs message bodies.
- Nothing but MCP messages may reach stdout in local mode; use the logger, never `System.out`.
- Test each tool through MCP with `McpAssured`, for protocol versions 2025-11-25 and 2026-07-28, against `FakeMidpoint`
  and the recorded fixtures (see `UserToolsTest`). Add every new midPoint tool to `SecretLeakTest` (no secret in any
  result or log line) and `RemoteModeTest` (acts with the exchanged token in remote mode). Add real-midPoint cases to
  a `*MidpointIT` (see `UserToolsMidpointIT`); `*StdioIT` tests cover the packaged jar over stdio.
- `ToolCalls` hands a tool a `Supplier<MidpointClient>`: check every argument first, then call `get()`. In remote mode
  `get()` exchanges the caller's token at the identity provider (once per call); never forward the caller's token.
