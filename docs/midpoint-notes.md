# midPoint behaviour as observed

What the dev midPoint (`dev/compose.yaml`, seed objects in `dev/midpoint/`) actually did, where the docs are silent or
differ. Observed on 2026-12-10 with images `evolveum/midpoint:4.8-latest` (4.8.15, PostgreSQL 16), `4.10-latest`
(4.10.6) and `4.11-latest` (4.11.1, both PostgreSQL 17). All three behaved the same unless a section says otherwise.
Mock fixtures recorded from these runs: `midpoint-client/src/test/resources/fixtures/<version>/`.

## Containers

- Tags: `<minor>-latest` exists for 4.8, 4.10 and 4.11 and follows the newest patch; patch tags exist too
  (`4.8.15`, `4.10.6`, `4.11.1`). Image label `org.opencontainers.image.version` gives the exact version.
- `MP_SET_midpoint_administrator_initialPassword` sets the administrator password on first start (4.8.1+ otherwise
  generates one).
- 4.8's default password policy allows at most 14 characters. A longer password in a seed object or the variable above
  makes the import fail with "Maximal size (14) was exceeded"; 4.10 and 4.11 accepted 15–16 characters.
- `MP_ENTRY_POINT=<dir>` copies `<dir>/post-initial-objects/*` into midPoint home, which imports them on first start and
  renames them to `*.done`. Files with an `<objects>` root holding several objects work.
- `GET /midpoint/actuator/health` answers `{"status":"UP"}` without authentication. It is UP before seed objects can be
  used, so `dev/wait-for-midpoint.sh` waits for a seeded user's `GET /ws/rest/self` instead. The 4.8 image also has
  a Docker healthcheck.
- With the image already pulled, every version was usable well within the wait script's 600-second default; not timed
  more precisely.

## `GET /ws/rest/self`

- Response: `{"user": {...}}`. `name` and `fullName` are plain JSON strings; `activation.effectiveStatus` is always present,
  `administrativeStatus` only when set explicitly.
- It includes `credentials.password.value.encryptedData` (cipher value) and ignores `exclude` options
  (`exclude=credentials`, `exclude=credentials/password/value`, with or without `options=raw`). The client must drop it.

## `POST /ws/rest/users/search`

- The query language text filter works in the body on all three versions (the 4.8 docs' example link is broken):
  `{"query": {"filter": {"text": "..."}, "paging": {"offset": 0, "maxSize": 3, "orderBy": "name"}}}`.
- Response: `{"object": {"@type": "…#ObjectListType", "object": [...]}}`. A single result is still a list. With no
  results the inner `object` key is missing. No total count.
- Without `orderBy` the order is unstable (it differed between versions), so paging needs `orderBy`. `orderBy: name`
  sorts ignoring case.
- `?exclude=credentials` is honoured here (unlike `/self`).
- midPoint's authorizations limit results: a user whose `#read` authorization covers only `<special>self</special>`
  gets only themself from any search.

## Query language matching

- Plain `contains` is case-sensitive (`name contains "ada"` does not find `ADA.Lovelace`).
- `[polyStringNorm]` on `name` and `fullName` ignores case and diacritics (`"zofie"` and `"žofie"` both find
  `Žofie Nováková`) and drops punctuation and spaces on both sides (`"\"pat\""` and `"o'brien"` find
  `Patrick "Pat" O'Brien`). A term that normalises to nothing (`"%"`, `"  "`) matches every user.
- `[origIgnoreCase]` ignores case but not diacritics. `[stringIgnoreCase]` works for `emailAddress`.
- `%` and `_` are not wildcards: `emailAddress contains[stringIgnoreCase] "%"` and `fullName contains[polyStringNorm] "_"`
  find nothing.
- Escaping: `\"` inside a double-quoted string is a literal quote. The term `x" or name = "administrator`, escaped,
  finds nothing. Prism's grammar has no other escape (see [ADR 0004](adr/0004-query-building.md)).

## Errors

- 401 (wrong password or unknown user): empty body, `WWW-Authenticate: Basic realm="midpoint"`.
- 403: an HTML error page (`text/html`), not an `OperationResult`. `GET /ws/rest/users/{oid}` needs
  `authorization-rest-3#getObject`; without it the answer is 403 even for an OID that doesn't exist.
- 500 on a query syntax error: `OperationResult` JSON with message "Unknown exception occurred" and a Java stack trace
  in `details`. Error bodies are not useful to pass on and may expose internals.

## REST authentication options (for M3)

Checked in each image's `common-security-3.xsd` (inside `BOOT-INF/lib/schema-<version>.jar`); not yet tried against an
identity provider.

- All three versions have the flexible-authentication `oidc` module with a `resourceServer` element
  (`OidcResourceServerAuthenticationModuleType`, "since 4.5"). It takes either `jwt` (`jwkSetUri`, symmetric key or
  trusted certificates, `trustedAlgorithm`) or `opaqueToken` (`userInfoUri`), both "since 4.8", each with `realm`,
  `issuerUri` and `nameOfUsernameClaim`.
- 4.8 and 4.10 also accept `realm`, `issuerUri`, `jwkSetUri`, `nameOfUsernameClaim` and the key settings directly on
  `resourceServer`; 4.11 removed those, leaving only `jwt` and `opaqueToken`.
- So a bearer-token REST login is possible on every supported version, without `Switch-To-Principal`. M3 must verify
  it with Keycloak, including which claim maps to the midPoint user.
