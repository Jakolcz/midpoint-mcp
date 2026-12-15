# Changelog

All notable changes are recorded here. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and versions follow [Semantic Versioning](https://semver.org/).

## [Unreleased]

## [0.1.0] - 2026-12-15

### Added

- `ping` tool that checks the server is running.
- Local mode (MCP over stdio) and remote mode (MCP over Streamable HTTP) from one build.
- Support for MCP protocol versions 2025-11-25 and 2026-07-28.
- `whoami` tool: the midPoint user the server acts as.
- `find_user` tool: users whose username, full name or e-mail address contains a text, ignoring case and accents,
  paged and sorted by username.
- midPoint connection settings `MIDPOINT_URL`, `MIDPOINT_USERNAME`, `MIDPOINT_PASSWORD` and `MIDPOINT_CA_FILE`;
  `https` is required unless midPoint runs on the same machine.
- One audit log line per midPoint tool call (user, tool, target OID, outcome, duration).
- Development midPoint in Docker Compose (`dev/compose.yaml`) with test users, and nightly tests against midPoint 4.8,
  4.10 and 4.11.
- `get_user_access` tool: a user's roles, orgs, services, archetypes and directly assigned resources, with whether each
  is assigned directly and applied.
- `list_user_accounts` tool: a user's accounts as midPoint stores them, read without contacting the target systems.
- `list_provisioning_errors` tool: users with failed provisioning operations in the last 1 to 90 days.
- `explain_provisioning_failure` tool: the facts midPoint stored about a user's failures and a category set by fixed
  rules (`target_unreachable`, `credentials_rejected`, `account_already_exists`, `mapping_error`, `unknown`).
- Development midPoint gains an OpenLDAP target system and `dev/seed-failures.sh`, which seeds four provisioning
  failures.
- Remote mode logs users in: every request needs an access token from the identity provider (`OIDC_ISSUER_URL`) with
  the server's public URL (`MCP_PUBLIC_URL`) as its audience, and the server publishes OAuth protected-resource
  metadata for MCP clients. Each tool call exchanges the user's token for a midPoint token (RFC 8693, as
  `OIDC_CLIENT_ID` with `OIDC_CLIENT_SECRET`, optionally for `MIDPOINT_TOKEN_AUDIENCE`), so the user acts as
  themself in midPoint.
- In remote mode an MCP session belongs to the user who opened it; anyone else using its ID gets 404.
- Remote mode refuses to start without its settings or with `MIDPOINT_USERNAME` or `MIDPOINT_PASSWORD` set, and doesn't
  serve the older SSE transport (MCP 2024-11-05).
- Releases: a zip with the server (needs Java 25), the container image `ghcr.io/jakolcz/midpoint-mcp` for amd64 and
  arm64, and the Helm chart `oci://ghcr.io/jakolcz/charts/midpoint-mcp` for remote mode, with SBOMs and signed build
  provenance.
- [Admin guide](https://github.com/Jakolcz/midpoint-mcp/blob/main/docs/admin-guide.md) for remote mode.
- Development stack gains Keycloak with the test users and a security policy that lets midPoint's REST accept its
  tokens; nightly tests run remote mode against it.
