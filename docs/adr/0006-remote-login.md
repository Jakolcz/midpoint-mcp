# ADR 0006: Remote mode logs users in with OIDC and exchanges their tokens for midPoint

Status: accepted (2026-12-11)

## Context

Remote mode serves many users over Streamable HTTP. The brief's security rule 2: each user acts as themself; the
server validates the user's token including its audience, exchanges it for one midPoint accepts, never forwards it and
never falls back to an admin account. A service account with `Switch-To-Principal` is allowed only as an explicit
opt-in. Plan 0004 chose token exchange only (D1), the public MCP URL as the audience (D2), binding sessions to users
(D3), a WireMock identity provider for pull-request tests (D4) and RFC 8693 identity providers, tested with Keycloak
(D5).

What the MCP specification (2025-11-25 and 2026-07-28) asks of a protected server: OAuth Protected Resource Metadata
(RFC 9728), 401 with `WWW-Authenticate` naming it, accepting only tokens issued for this server, never passing the
client's token on to upstream APIs, and binding sessions to the user (a SHOULD). stdio takes credentials from the
environment instead, so local mode is unchanged.

What we observed (plan 0004, task 1; [docs/midpoint-notes.md](../midpoint-notes.md)):

- midPoint 4.8, 4.10 and 4.11 accept OIDC access tokens on REST through the `oidc` module (`resourceServer/jwt`),
  mapping a claim (here `preferred_username`) to the user's name. They check the signature and expiry, but no
  audience, so midPoint accepts any token its identity provider signs.
- Keycloak 26.8's standard token exchange works for this: the exchanged token keeps the user and carries midPoint's
  audience. It requires the exchanging client in the subject token's audience.
- The MCP extension (3.0.0.Alpha1) does not bind a session to its user; each request runs with its own caller's
  identity.

## Decision

- **One artifact, two modes** (ADR 0003). The `remote` profile turns on quarkus-oidc and quarkus-oidc-client; local
  mode leaves both off.
- **Login.** Every request to `/mcp` needs a JWT access token from `OIDC_ISSUER_URL` whose audience contains
  `MCP_PUBLIC_URL`, checked by quarkus-oidc (signature, issuer, expiry, audience). The metadata is served at
  `/.well-known/oauth-protected-resource/<path of MCP_PUBLIC_URL>` and named in the 401's `WWW-Authenticate`.
- **Exchange per tool call.** `ToolCalls` exchanges the caller's token at the identity provider (RFC 8693, as
  `OIDC_CLIENT_ID`, optionally for `MIDPOINT_TOKEN_AUDIENCE`) and gives the tool a midPoint client that sends only the
  exchanged token. Neither token is kept after the call. A refused exchange stops the call before midPoint; the
  provider's answer goes into no message or log line.
- **No fixed account.** Remote mode refuses to start with `MIDPOINT_USERNAME` or `MIDPOINT_PASSWORD` set, or without
  `MCP_PUBLIC_URL`, `OIDC_CLIENT_ID` or `OIDC_CLIENT_SECRET`. The audience falls back to a placeholder no token
  carries, because quarkus-oidc reads an empty audience as "don't check" and the HTTP listener starts before the
  startup check.
- **Sessions belong to their user.** An HTTP filter after the security checks answers 404 to a request carrying
  another user's `Mcp-Session-Id` (POST, GET, DELETE) and to unknown session IDs. The legacy SSE transport
  (2024-11-05), which the extension can't switch off and whose connections can't be bound the same way, answers 404 in
  remote mode.
- **Audit.** The log line names the caller by the token's principal name (`upn`, else `preferred_username`, else
  `sub`).

## Alternatives

- **Forward the caller's token to midPoint.** midPoint would accept it (it checks no audience), but the specification
  and rule 2 forbid it: midPoint would hold a token meant for this server, and audiences would mean nothing.
- **Service account with `Switch-To-Principal`** (D1, option B). Needs a midPoint account that may act as anyone and a
  lookup of the user's OID first; every supported midPoint has the `oidc` module, so it would serve only companies
  that can't configure it. Left for a later plan if one asks.
- **Cache exchanged tokens.** Saves one identity-provider call per tool call but keeps tokens in memory. Not needed
  yet.
- **Identity providers without RFC 8693**, such as Entra ID's on-behalf-of flow (D5, option B). quarkus-oidc-client
  has that grant, but we can't test it; it ships when someone can.

## Consequences

- Companies configure midPoint's `oidc` REST module (at the same `order` as `httpBasic`, or bearer requests fail) and
  an identity-provider client that may exchange tokens and is in the audience of users' tokens for this server.
- midPoint trusts every token its identity provider signs, whatever its audience. That is midPoint's setting, not
  this server's; the README says so.
- One identity-provider round trip per tool call.
- Pull-request tests run against WireMock (no Docker); the nightly runs the packaged jar against Keycloak and each
  midPoint version.
