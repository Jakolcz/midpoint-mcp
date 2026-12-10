# Changelog

All notable changes are recorded here. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and versions follow [Semantic Versioning](https://semver.org/).

## [Unreleased]

### Added

- `ping` tool that checks the server is running.
- Local mode (MCP over stdio) and remote mode (MCP over Streamable HTTP, no authentication yet) from one build.
- Support for MCP protocol versions 2025-11-25 and 2026-07-28.
- `whoami` tool: the midPoint user the server acts as.
- `find_user` tool: users whose username, full name or e-mail address contains a text, ignoring case and accents,
  paged and sorted by username.
- midPoint connection settings `MIDPOINT_URL`, `MIDPOINT_USERNAME`, `MIDPOINT_PASSWORD` and `MIDPOINT_CA_FILE`;
  `https` is required unless midPoint runs on the same machine. midPoint tools work in local mode only until remote
  mode gets per-user login.
- One audit log line per tool call (midPoint user, tool, target OID, outcome, duration).
- Development midPoint in Docker Compose (`dev/compose.yaml`) with test users, and nightly tests against midPoint 4.8,
  4.10 and 4.11.
