# 0004: Remote mode

Status: done
Next step: none; M4 (distribution) continues in plan 0005.

## Goal

Milestone M3 from [docs/brief.md](../brief.md): a company hosts the server over Streamable HTTP for many users. Each
user logs in through the company's OIDC provider; the server validates the token (signature, issuer, expiry, audience),
exchanges it for a token meant for midPoint, and calls midPoint as that user. The midPoint tools from M1 and M2 work in
remote mode with no change to their names or results. Tested against Keycloak and the dev midPoint on 4.8, 4.10 and
4.11, with two users who see different data, over MCP protocol versions 2025-11-25 and 2026-07-28. Local mode (stdio)
stays as it is.

## Out of scope

- Container image, Helm chart, TLS termination, admin guide (M4). In M3 the server listens on plain HTTP and is expected
  behind a TLS-terminating proxy; the README says so.
- Several midPoints or several identity providers per server.
- Browser-based MCP clients (CORS), rate limiting, and refresh tokens (the MCP client handles those with the IdP).
- Identity providers whose exchange is not RFC 8693, such as Entra ID's on-behalf-of flow (see open questions).
- Anything that writes to midPoint. The read-only rules and the M2 authorizations are unchanged.

## Evidence gathered (2026-12-11)

- **MCP authorization** (spec pages for 2025-11-25 and 2026-07-28, read in full; same rules in both unless noted):
  - Authorization applies to HTTP only; stdio "SHOULD NOT follow this specification" and takes credentials from the
    environment. So local mode stays as it is.
  - The server MUST serve OAuth Protected Resource Metadata (RFC 9728) naming at least one authorization server, and
    advertise it through `WWW-Authenticate: Bearer resource_metadata="…"` on 401 or at
    `/.well-known/oauth-protected-resource[/<path>]`. Invalid or expired tokens MUST get 401; missing scopes SHOULD get
    403 `insufficient_scope`.
  - The server MUST validate that tokens were issued for it (audience, RFC 8707), MUST NOT accept other tokens, and MUST
    NOT pass the client's token through to upstream APIs; for those it acts as an OAuth client with its own token.
  - Clients MUST send `resource` (the server's canonical URI, e.g. `https://mcp.example.com/mcp`) in authorization and
    token requests, whether or not the authorization server supports it.
  - Client registration, in the clients' order of preference: pre-registration, Client ID Metadata Documents (CIMD),
    Dynamic Client Registration. 2026-07-28 deprecates DCR.
  - Sessions: 2025-11-25 has `Mcp-Session-Id`; servers MUST verify every request, MUST NOT use sessions for
    authentication, SHOULD bind session IDs to the user (`<user_id>:<session_id>`). 2026-07-28 removes protocol
    sessions (stateless); the same advice applies to state handles.
  - 2026-07-28 also adds: RFC 9207 `iss` checks and per-issuer credentials (client side), `offline_access` not to be
    advertised by servers, scope hierarchies.
- **Quarkus** (MCP server 3.0.0.Alpha1 and quarkus-oidc 4.0.x, docs plus sources in the local Maven repository):
  - `quarkus-mcp-server-oidc` is in the platform BOM (4.0.2). Its guide protects `/mcp/*` with
    `quarkus.http.auth.permission.*`, requires an audience with `quarkus.oidc.token.audience`, and turns on the metadata
    endpoint with `quarkus.oidc.resource-metadata.enabled=true` (also `.resource`, `.scopes`, `.authorization-server`,
    `.force-https-scheme`). quarkus-oidc puts `resource_metadata` into its `WWW-Authenticate` header itself.
  - The guide does no token exchange. `quarkus-oidc-client` has the RFC 8693 grant (`grant.type=exchange`,
    `grant-options.exchange.audience`); the subject token is passed per request (`getTokens(Map)`); how the direct API
    caches exchanged tokens is not documented.
  - The extension does **not** bind a 2025-11-25 session to its user: `StreamableHttpMcpMessageHandler` looks sessions up
    by ID only, for POST, GET (server-sent stream) and DELETE. Each request runs with its own caller's identity, and
    session IDs are random UUIDs (`ConnectionManager.connectionId()`). So another logged-in user who learns a session ID
    could end that session or read its server-sent messages, but not call tools as its owner.
  - `McpAssured` has `setBearerToken`. `quarkus-test-oidc-server` (WireMock-based OIDC server for tests) is in the
    Quarkus BOM.
- **midPoint** (docs for 4.8, 4.10 and master; not yet observed):
  - REST accepts OIDC bearer tokens through the flexible-authentication `oidc` module with `resourceServer/jwt`
    (or `opaqueToken`) in a REST sequence. Key sources: `issuerUri`, `jwkSetUri`, a certificate or a key store.
    `nameOfUsernameClaim` (default `sub`) names the claim that identifies the user; which user property it is matched
    against is not stated. The 4.8 and 4.10 pages show the same structure (plus deprecated flat fields).
  - The docs say nothing about checking `aud` or `iss`.
  - `Switch-To-Principal: <user OID>` lets a user with `authorization-rest-3#proxy` act as another user over REST.
  - The REST docs call OAuth2 the recommended approach and impersonation the fallback.
- **Keycloak** (26.8.2 is current; image `quay.io/keycloak/keycloak`):
  - Standard token exchange (RFC 8693, V2) is supported and on by default since 26.2. The requesting client must be
    confidential, have the "Standard token exchange" switch on, and appear in the subject token's `aud`. `audience`
    narrows the audiences the client scopes give; it can't add one. No new session, no refresh token by default, the
    expiry is capped at the subject token's. Not supported: the `resource` parameter in exchange, impersonation.
  - RFC 8707 `resource` is ignored unless the experimental `resource-indicators` feature is on; with it, `aud` becomes
    only the `resource` value. Keycloak's MCP guide therefore puts the MCP URL into `aud` with an Audience mapper
    ("Included Custom Audience") in a client scope.
  - CIMD is experimental (`--features=cimd`, 26.6+); DCR is supported. Keycloak rates its MCP conformance as
    experimental for 2025-11-25 and 2026-07-28.
  - Realm import at start: files in `/opt/keycloak/data/import` plus `start-dev --import-realm`.

## Decisions

Approved by the owner on 2026-12-11 with the recommended option for each of D1–D5.

- **D1. How the user's identity reaches midPoint.**
  - **A (recommended): token exchange only.** The server exchanges the user's token at the IdP (RFC 8693) for one whose
    audience is midPoint and sends it as `Authorization: Bearer` to midPoint, whose OIDC REST module validates it and
    maps it to the midPoint user. Every supported midPoint has the module (docs; task 1 verifies). No account in
    midPoint can act for others, so a server compromise exposes only tokens of users active at that time.
  - B: A plus the brief's opt-in fallback: a service account with `#proxy` and `Switch-To-Principal`, for companies whose
    midPoint REST has no OIDC. The server would have to find the user's OID as the service account first, and a second
    security path doubles the tests. Could be its own plan after M3 if a company needs it.
- **D2. Token audience and resource identifier.**
  - **A (recommended): the public MCP URL.** One setting (e.g. `MCP_PUBLIC_URL=https://mcp.example.com/mcp`) is the
    resource in the metadata and the audience every token must carry, as the spec's canonical URI. With Keycloak that's
    an Audience mapper with a custom audience; since Keycloak's exchange also requires the server's client ID in `aud`,
    the dev realm puts both there and task 1 checks the exact setup.
  - B: the server's client ID at the IdP (`midpoint-mcp`) as the audience. Simpler with Keycloak (one "Included Client
    Audience" mapper serves both checks), but not the URL that MCP clients send as `resource`, so IdPs that honour
    `resource` would issue tokens this server rejects.
- **D3. Binding 2025-11-25 sessions to their user.**
  - **A (recommended): a small route filter in `server`.** It remembers the token's issuer and subject when a session
    starts, and answers 404 (as for an unknown session) when another user sends that session ID, for POST, GET and
    DELETE. Entries leave with the session. Meets the spec's SHOULD; also report the gap upstream.
  - B: rely on unguessable session IDs and per-request identity (evidence above). Nothing to build, but a leaked session
    ID would let another user end the session or read its server-sent messages.
- **D4. Pull-request tests without Docker.**
  - **A (recommended): `quarkus-test-oidc-server` (test scope; brings WireMock).** It signs tokens with any issuer,
    audience and expiry and answers the exchange request, so PR tests cover: no token, expired, wrong issuer, wrong
    audience, exchange refused, and that `FakeMidpoint` only ever receives the exchanged token. Real Keycloak runs in
    the nightly.
  - B: Keycloak Dev Services (Testcontainers) in `./mvnw verify`. A real IdP on every PR, but Docker becomes a
    requirement of the build, and each run waits for Keycloak.
- **D5. Which IdPs M3 claims to support.**
  - **A (recommended): any OIDC provider with RFC 8693 token exchange and JWT access tokens, tested with Keycloak
    26.8.** The README lists the IdP requirements (JWKS, audience, exchange) with a Keycloak example.
  - B: also Entra ID's on-behalf-of flow (`jwt-bearer` grant, which `quarkus-oidc-client` has). Untestable without an
    Entra tenant, so it would ship unverified.

## Decided here (no owner decision needed)

- One artifact, as in ADR 0003. OIDC is off in local mode (`quarkus.oidc.tenant-enabled=false`) and on in the remote
  profile; stdio still opens no port and needs no OIDC setting. Keycloak Dev Services stay off.
- Remote mode refuses to start when the OIDC settings are missing or when `MIDPOINT_USERNAME` or `MIDPOINT_PASSWORD` is
  set: there is no fallback account (security rule 2). Local mode ignores the OIDC settings.
- The whole `/mcp` path needs a valid token, `ping` included; the metadata endpoint is public. Tokens are JWTs checked
  against the IdP's JWKS (signature, issuer, expiry, audience); opaque tokens and introspection are left to quarkus-oidc
  configuration and untested.
- The server exchanges the token once per tool call and keeps neither token after the call. If latency matters later,
  a cache keyed by the incoming token comes in its own change.
- `midpoint-client` stays plain Java: it gains bearer authentication per call over the one shared `HttpClient`;
  `MidpointConfig` keeps its https rule (bearer tokens are credentials too).
- The audit line's user is the token's principal name: `upn`, else `preferred_username`, else `sub` (quarkus-oidc's
  order; task 3 took it instead of `preferred_username` alone, which missed Entra's `upn`). Tokens, the client secret and IdP response
  bodies are never logged; IdP and midPoint errors become server-written tool errors that name the failing step
  (exchange refused, midPoint rejected the exchanged token) and the setting to check.
- The metadata advertises the scopes set in configuration (none by default) and never `offline_access`.
- Dev setup: Keycloak in `dev/compose.yaml` with an imported realm `midpoint`: confidential client `midpoint-mcp`
  (standard token exchange on), client `midpoint` as the exchange audience, users `mcp.reader` and `mcp.self` named as
  in midPoint, and a test-only client with direct access grants so ITs can log users in (dev realm only). midPoint's
  security policy gains an OIDC REST module beside Basic, so the local-mode ITs keep working.
- What midPoint and Keycloak actually do (claim mapping, `aud`/`iss` checks, issuer hostname inside and outside Docker)
  goes to `docs/midpoint-notes.md`. If midPoint accepts tokens not meant for it, the README says so; the server still
  never forwards the user's token, and a test proves it.

## Open questions (not blocking)

- Entra ID (on-behalf-of) and other non-RFC-8693 IdPs: a later plan if a company asks.
- `Switch-To-Principal` fallback (if D1 stays A): a later plan if a company asks.
- Which MCP clients can complete the login against Keycloak (pre-registration, CIMD, DCR). Not tried in task 7: no
  Claude Code CLI on the dev machine, and MCP Inspector would first be downloaded from npm (waits for the owner). The
  README says remote mode is tested only with a client that gets its tokens from Keycloak directly.

## Tasks

- [x] 1. Dev stack: Keycloak container and realm, midPoint OIDC REST module in the seed objects. On 4.8, 4.10 and 4.11
  record: the module config each version accepts, which user property the claim matches, whether midPoint checks
  `aud`, `iss` and expiry, its 401 for a bad token, Basic still working beside it; Keycloak exchange (required `aud`,
  `sub` and `preferred_username` kept, expiry); the issuer URL seen from the host and from containers.
- [x] 2. `midpoint-client`: bearer authentication per call over the shared `HttpClient`; unit tests.
- [x] 3. `server`: remote login (quarkus-oidc, `quarkus-mcp-server-oidc`, metadata, audience), token exchange per tool
  call, per-user midPoint calls, startup refusals, audit user, error messages per mode. MCP tests for both protocol
  versions with D4's test server: 401 with `resource_metadata` for no, expired, wrong-issuer and wrong-audience tokens;
  tools run with the exchanged token; `FakeMidpoint` never sees the incoming token; local mode unchanged.
  `RemoteModeTest` becomes the test of these rules.
- [x] 4. Session binding (D3) with tests: a second user reusing a session ID gets 404 on POST, GET and DELETE.
- [x] 5. `SecretLeakTest` covers remote mode: incoming and exchanged tokens and the client secret never appear in any
  result or log line.
- [x] 6. Real-IdP tests (`RemoteModeMidpointIT`): the packaged jar in remote mode, Keycloak and the seeded midPoint on all
  three versions; `mcp.reader` and `mcp.self` log in, call every tool over both protocol versions and see different
  data; a token for another audience is refused. Nightly starts Keycloak; actionlint clean.
- [x] 7. ADR 0006 (remote login and token exchange); README (remote setup, IdP requirements with the Keycloak example,
  midPoint OIDC module, security model), CHANGELOG, CLAUDE.md (rule 2, commands), `docs/midpoint-notes.md`. Try a
  real MCP client against the dev stack.
- [x] 8. PR: CI green, and the nightly green for all three versions.

## Verification

| Check | Command | Expected |
|---|---|---|
| Build and PR tests | `./mvnw verify` | `BUILD SUCCESS`; remote-mode, session and leak tests pass for both protocol versions; no Docker needed |
| Dev stack | `docker compose -f dev/compose.yaml up -d`, `dev/wait-for-midpoint.sh`, `dev/seed-failures.sh` with `MP_VER` 4.8, 4.10, 4.11 | Keycloak issues tokens for both users; midPoint accepts an exchanged token as that user |
| Real midPoint | `./mvnw verify -Pmidpoint-it` against each version | all `*MidpointIT` pass, local and remote; the two users see different data |
| Workflows | `actionlint` | no output, exit 0 |
| Nightly | runs on the PR (it changes `dev/**`) | all three matrix jobs green |

## Progress log

- 2026-12-11: Plan 0003 closed. Researched for this draft: the MCP authorization spec (2025-11-25 and 2026-07-28),
  Quarkus MCP OIDC and OIDC client docs, the MCP extension's HTTP transport source (no session-to-user binding),
  midPoint's OIDC REST module and impersonation docs for 4.8, 4.10 and master, and Keycloak 26.8's token exchange, MCP
  guide, resource indicators and CIMD. Nothing observed on a running midPoint or Keycloak yet. Draft waits for the
  owner's decisions D1–D5.
- 2026-12-11: Owner approved the draft with the recommended options for D1–D5. Plan moved out of `drafts/`.
- 2026-12-11: Task 1 done. `dev/compose.yaml` gains Keycloak 26.8 (26.8.2) on `localhost:8180` with realm
  `dev/keycloak/midpoint-realm.json`: `midpoint-mcp` (confidential, standard token exchange, secret is the leak marker
  `Mkr.Kc.Client1`), `midpoint` (audience of exchanged tokens), `mcp-test` (password grant, stands in for an MCP
  client; its tokens carry `aud` `midpoint-mcp` and `http://localhost:8081/mcp`), `other-app` (an unrelated client),
  users `mcp.reader`, `mcp.self` and `kc.only` (not in midPoint); "full scope allowed" off. `060-security-policy.xml`
  replaces midPoint's default security policy (post-initial import overwrites) with one whose REST sequence has an
  `oidc` module (`jwt`, `jwkSetUri` at `keycloak:8080`, `preferred_username`) beside Basic. `wait-for-midpoint.sh`
  also waits for the realm. On 4.8.15, 4.10.6 and 4.11.1, each from an empty database: midPoint maps
  `preferred_username` to the user's `name`, checks signature and expiry (60 seconds of skew) but no audience and, with
  `jwkSetUri`, no issuer, so it accepts any token the realm signs, also the user's token meant for the MCP server; 401
  with RFC 6750 `invalid_token` for bad, malformed and expired tokens, plain 401 for users it doesn't have. The `oidc`
  module must share Basic's order, else every bearer request is 500. Keycloak's exchange needs the server's client ID in the subject token's
  `aud` (so D2's tokens carry both the URL and `midpoint-mcp`), keeps `sub` and `preferred_username`, and caps the
  expiry at the subject token's. Details in `docs/midpoint-notes.md`. All 24 real-midPoint tests from M1 and M2 pass
  on every version with the new policy; `./mvnw verify` and actionlint pass. Remote-mode ITs will listen on 8081
  (midPoint has 8080). For the README (task 7): midPoint REST trusts every token of its issuer.
- 2026-12-11: Task 2 done. `MidpointClient.withBearerToken(token)` returns a client that acts as the token's user and
  shares the original's `HttpClient`; closing it closes nothing. Tokens must be RFC 6750 b64tokens, so nothing can end
  the header, and a rejected one is never echoed. `MidpointConfig` takes no user at all (username and password both
  null) for remote mode, whose client then refuses calls until it has a token. Tests: the bearer header alone is sent,
  the connections survive closing a bearer client (a mutation that closes them fails it), calls without a user or token
  never reach midPoint, malformed tokens are rejected. `./mvnw verify` passes.
- 2026-12-11: Task 3 done. `server` gains `quarkus-mcp-server-oidc` (brings quarkus-oidc), `quarkus-oidc-client`, and
  for tests `quarkus-test-oidc-server` (WireMock, D4). Local mode turns OIDC and the OIDC client off; the `remote`
  profile requires a token on `/mcp` (ping too) for audience `MCP_PUBLIC_URL` from `OIDC_ISSUER_URL`, serves the
  protected-resource metadata at `/.well-known/oauth-protected-resource/mcp` (named in the 401's `WWW-Authenticate`,
  https by default), and exchanges the caller's token once per tool call as `OIDC_CLIENT_ID` (`TokenExchange`;
  optional `MIDPOINT_TOKEN_AUDIENCE`). `ToolCalls` hands tools the no-user client with the exchanged token; the audit
  line names the caller; a refused exchange and midPoint's 401 get remote-mode messages; the identity provider's answer
  never reaches a message. `RemoteSettings` stops remote mode at startup on a fixed midPoint account, a missing
  `MCP_PUBLIC_URL`, `OIDC_CLIENT_ID` or `OIDC_CLIENT_SECRET`, or a public URL that is no absolute URL; a missing
  `OIDC_ISSUER_URL` is refused by quarkus-oidc first, in its words (`quarkus.oidc.auth-server-url`). The audience
  falls back to a placeholder no token carries: an unset one would make quarkus-oidc skip the check, and the HTTP
  listener starts before the startup check runs. HTTP without the remote profile still refuses midPoint tools.
  Tests: `RemoteModeTest` (12, both protocol versions) covers 401 with the metadata URL, the metadata, expired,
  foreign-issuer, foreign-audience and malformed tokens, every tool acting with the exchanged token (one exchange per
  call; midPoint never sees the caller's token), two users with their own tokens and audit lines, a refused exchange
  (midPoint not called, provider text not shown), midPoint's 401, and ping needing a token. Mutations: forwarding the
  caller's token fails 4 tests, dropping the audience check fails the foreign-audience case. `RemoteStartupIT` runs the
  packaged jar for the four refusals. `./mvnw verify` passes; local mode logs no OIDC warnings and stdout stays clean.
  For task 6: over plain-HTTP localhost the metadata URL needs `quarkus.oidc.resource-metadata.force-https-scheme=false`.
- 2026-12-11: Task 4 done. `SessionOwners`, an HTTP filter (priority 50: after authentication at 200 and the `/mcp`
  permission check at 100, before every route) active in remote mode only, records the issuer and subject of whoever
  receives a new `Mcp-Session-Id` and answers 404 to any request carrying that ID from someone else, for POST, GET and
  DELETE alike, and to an ID it doesn't know (fails closed). An owner is forgotten after the owner's successful DELETE
  or the extension's idle timeout (`quarkus.mcp.server.connection-idle-timeout`, 30 minutes). The legacy SSE transport
  (2024-11-05, `/mcp/sse` and `/mcp/messages/…`) can't be switched off in the extension and has unbound connections of
  its own, so the filter answers 404 there; no supported protocol version uses it. A first try as a Vert.x route at
  `ROUTE_ORDER_BEFORE_DEFAULT` ran after the MCP route, so a refused GET opened a server-sent stream and the test hung;
  the test class now has a 60-second timeout. Tests (`SessionBindingTest`): another user's POST, GET and DELETE are 404
  and leave the session alive, the owner with a fresh token keeps it, the owner's DELETE ends it, unknown IDs and the
  legacy SSE paths are 404; dropping the owner comparison fails the first. `./mvnw verify` passes. Not done: reporting
  the gap upstream (D3) is a public GitHub issue and waits for the owner's go-ahead.
- 2026-12-11: Task 5 done. `RemoteSecretLeakTest` runs `SecretLeakTest`'s calls of every tool for every seeded user in
  remote mode (the shared parts moved into static helpers), plus the ways that fail: an exchange the identity provider
  refuses with an error that echoes the subject token, midPoint's 401, and expired and foreign-audience tokens at the
  HTTP door. Nothing in any result, tool error, 401 response or log line (all loggers, stack traces included) may
  contain the caller's, the refused, the expired or the foreign token, a token's signature alone, the exchanged token,
  the client secret or its Basic header, nor any of midPoint's secrets from the fixtures. Proved with two mutations,
  each failing it: `TokenExchange` logging the provider's error (quarkus-oidc-client puts the response body into the
  exception) and the audit logger writing the exchanged token. For the README (task 7): quarkus-oidc-client logs that
  body at DEBUG, so `io.quarkus.oidc` must not run at DEBUG in production. `./mvnw verify` passes.
- 2026-12-11: Task 6 done. `RemoteModeMidpointIT` (named `*MidpointIT` so the `midpoint-it` profile and the nightly
  pick it up) starts the packaged jar in remote mode on `127.0.0.1:8081` (the audience the dev realm gives `mcp-test`)
  with `force-https-scheme=false` for plain HTTP, gets real tokens from the dev Keycloak by password grant, and checks:
  `mcp.reader` and `mcp.self` call every tool over 2025-11-25 and 2026-07-28 and see different data (whoami, find_user,
  list_provisioning_errors; 403 for the self-only user on another user, its own account visible), no token and a token
  of `other-app` (which midPoint itself would accept) are 401 with the metadata URL in the challenge, the metadata names
  the public URL and the realm, and no JWT (`eyJ`), client secret or seeded marker appears in a result or the jar's
  log. Passed with all 24 M1 and M2 real-midPoint tests on 4.8.15, 4.10.6 and 4.11.1, each from an empty database.
  The nightly needed no new step (compose starts Keycloak, the wait script waits for the realm); its step names and
  comment say so now. actionlint clean, `./mvnw verify` passes. The nightly itself runs on the PR (task 8).
- 2026-12-11: Task 7 done. ADR 0006 (remote login and token exchange: what the spec, midPoint and Keycloak required,
  the decisions, why not forwarding tokens, `Switch-To-Principal`, a token cache or non-RFC-8693 providers). README:
  status M3, a remote-mode section (how a call works, settings, what the identity provider, midPoint's `oidc` module
  with its order, and MCP clients need, the Keycloak setup, and before-you-deploy notes: midPoint trusts every token
  of its issuer, no `io.quarkus.oidc` DEBUG logging, no 2024-11-05 SSE), trying remote mode on the dev stack, the
  settings per mode (an internal CA for the identity provider via Quarkus' TLS registry, marked untested), the audit
  user, supported clients and the security model. CHANGELOG, and CLAUDE.md's commands (rule 2 changed in task 3).
  `docs/midpoint-notes.md` was written in task 1. Links and anchors of the edited docs resolve; code unchanged since
  task 6's `./mvnw verify`. Not done: trying a real MCP client (see open questions).
- 2026-12-11: PR #8 opened; all 9 checks green (CI, CodeQL, dependency review, actionlint, nightly on 4.8, 4.10 and
  4.11). The owner's review left 7 inline comments, all valid and all handled. `ToolCalls` hands tools a
  `Supplier<MidpointClient>` that exchanges the token on the first `get()`, which tools call after checking their
  arguments: bad arguments no longer cost an identity-provider round trip, and a failed exchange logs the checked
  target OID. `SessionOwners`: tokens must carry `sub` (`quarkus.oidc.token.subject-required`), and a JWT without a
  non-blank issuer and subject or a principal without a name owns nothing (fails closed); owners are refreshed only
  with `computeIfPresent`, so a concurrent request can't bring back a deleted session, and an entry is dropped before
  the response goes out when the session's DELETE succeeds or the extension answers 404. `RemoteSettings` also
  requires `MIDPOINT_URL` and builds the midPoint client at startup (a bad URL or CA file stops the server), refuses an
  `OIDC_ISSUER_URL` that is plain HTTP to another machine (`MidpointConfig.isLoopback` is public now), and checks
  `MCP_PUBLIC_URL` in the form quarkus-oidc reads it (unstripped, lowercase scheme, no user info, commas or `*`).
  README: the 401's metadata URL follows the request's `Host` behind a reverse proxy (untested), and tokens need
  `sub`. `RemoteModeMidpointIT` bounds the server's shutdown, deletes its log and covers `kc.only` (midPoint's 401,
  inside the leak scan). New tests: `RemoteSettingsTest`, `SessionOwnersTest`, three in `RemoteModeTest`, the
  lifecycle in `SessionBindingTest`, three refusals in `RemoteStartupIT`; mutations (exchanging eagerly, dropping the
  404 clean-up) each fail theirs. `./mvnw verify` passes.
- 2026-12-14: Review fixes pushed (`d1e0cbd`): all 9 checks green again, including the nightly on 4.8, 4.10 and 4.11.
  Second review round: no blocking issues, 2 small comments, both handled. `find_user` rejects a query with a
  backslash or control character before it takes the client, so such input no longer reaches the identity provider
  (`MidpointClient.isSearchTerm`, sharing `Mql`'s rule through `Mql.quotable`). `isSafeIssuer` checks the value
  unstripped, as quarkus-oidc gets it, and rejects user info, which the metadata would publish. Tests for both;
  dropping the early check fails the remote test. `./mvnw verify` passes.
- 2026-12-14: Second-round fixes pushed (`7805ea3`): all 9 checks green, including the nightly on 4.8, 4.10 and 4.11.
  PR #8 merged into `main` (`c3c72de`; CI and CodeQL green on the merge commit). Plan closed. Left open: reporting the
  session-binding gap upstream (task 4, waits for the owner) and trying a real MCP client (open questions).
