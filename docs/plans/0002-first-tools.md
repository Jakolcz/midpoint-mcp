# 0002: First real tools, local mode

Status: done
Next step: none; M2 continues in plan 0003 (provisioning diagnosis).

## Goal

Milestone M1 from [docs/brief.md](../brief.md): in local mode (stdio, the user's own credentials) the assistant can
call `whoami` and `find_user` against a real midPoint 4.8, 4.10 or 4.11. A Docker Compose file starts a development
midPoint with seeded users. Every pull request tests the tools through MCP against a mocked midPoint API; a nightly
workflow runs real-midPoint tests for each supported version.

M1 is also where security rules 3–7 first apply to real data: dedicated result records, untrusted-text limits and
pagination, the escaping query builder, one audit line per tool call, and a custom CA for TLS.

## Out of scope

- Shadows, accounts, provisioning errors, audit records and the seeded-secret leak test across all tools (M2).
- Verifying `noFetch` as a REST option, which plan 0001 assigned to M1. Moved to M2: neither M1 tool reads shadows, and
  the dev midPoint gets its first resource (and so its first shadows) when M2 seeds failures.
- Remote mode, OIDC, token exchange (M3). M1 only records what each midPoint version offers for REST authentication.
- Container image, Helm, releases (M4). Writing to midPoint: never.

## Versions (looked up 2026-12-10)

| Component | Version | Source |
|---|---|---|
| midPoint 4.8 LTS | 4.8.15 (2026-11-27), image `evolveum/midpoint:4.8-latest` | docs.evolveum.com/midpoint/release, Docker Hub |
| midPoint 4.10 | 4.10.6 (2026-11-27), image `evolveum/midpoint:4.10-latest` | same |
| midPoint 4.11 | 4.11.1 (2026-11-27), image `evolveum/midpoint:4.11-latest` | same |
| PostgreSQL | 16 for 4.8 (supports 14–16); 17 for 4.10 and 4.11 (`postgres:<n>-alpine`) | release notes, "Databases"; all three ran on these in task 1 |
| Compose layout | Evolveum's `midpoint-docker/docker-compose.yml`: `midpoint_data` (postgres), `data_init` (`midpoint.sh init-native` + `ninja.sh run-sql`), `midpoint_server` (`midpoint.sh container`) | github.com/Evolveum/midpoint-docker |

## Evidence gathered for the decisions

- **REST API** (support-4.8/4.10/4.11 docs): base `<midPoint>/ws/rest`. `GET /self` returns the authenticated user
  (response wrapper not documented). `POST /users/search` takes a `QueryType` body; the 4.10 docs show
  `{"query":{"filter":{"text":"emailAddress endsWith \"@evolveum.com\""}}}`, the 4.8 example link is broken. The response
  is `{"object":{"@type":"…#ObjectListType","object":[…]}}`; no total count is documented. Options are query parameters
  (`?options=raw&options=resolveNames`, `?exclude=…`). Errors: "usually" an `OperationResult` body on 4xx. REST
  authentication documented for all three versions: Basic, `Switch-To-Principal` (needs `authorization-rest-3#proxy`),
  SecQ. No OIDC or JWT for REST is documented there.
- **Query language strings** (Prism sources, not the docs, which don't say): the lexer
  (`AxiomQueryLexer.g4`) defines a double-quoted string as `"` then `\"` or any character except newline and `"`, then
  `"`. `AxiomStrings.fromDoubleQuoted` unescapes only `\"` to `"`; `toDoubleQuoted` escapes only `"`. A backslash is
  otherwise literal and cannot itself be escaped, so a value ending in `\` or containing `\"` can't be written
  unambiguously, and newlines can't be written at all. Unchanged since 2022 apart from license headers.
- **Structured XML/JSON filters** are marked deprecated ("still supported and maintained, but it will no longer be
  extended") in 4.8 and 4.10.
- **Matching rules**: string filters are case-sensitive by default; `[origIgnoreCase]`, `[polyStringNorm]` apply to
  PolyString (`name`, `fullName`), `[stringIgnoreCase]` to strings (`emailAddress`). Whether `contains` accepts them on
  each version is not documented: verify.
- **Containers**: no default administrator password since 4.8.1 (generated and logged on first start); startup "may take
  several minutes"; objects in a folder named by `MP_ENTRY_POINT` are copied into `/opt/midpoint/var` once, so
  `post-initial-objects/` can seed users and roles. Health endpoint path and the initial-password variable name are
  not confirmed by the pages read.

## Decisions

Approved by the owner on 2026-12-10 with the recommended option for each of D1–D5.


- **D1. Query building (rule 5).**
  - **A (recommended): midPoint Query Language text filter through an escaping builder** in `midpoint-client`. Paths,
    operators and matching rules are constants in our code; only values come from callers. A value is escaped by
    turning `"` into `\"`; a value containing `\` or any control character (including newline) is rejected with an
    argument error. That rule follows midPoint's own grammar and round-trips every accepted value exactly. MQL is
    Evolveum's current format.
  - B: structured JSON filters built with Jackson (`{"substring":{"path":"name","value":…}}`). No escaping needed by
    construction, but the format is deprecated and the REST docs show no substring example.
  - Either way, a real-midPoint test sends hostile terms such as `x" or name = "administrator` and checks that no extra
    users come back. Recorded as ADR 0004.
- **D2. Credentials and connection in local mode.** MCP clients start a stdio server as a child process and pass
  environment variables from their own config (`claude mcp add -e KEY=value`, `"env"` in `.mcp.json`).
  - **A (recommended):** `MIDPOINT_URL` (base URL including the context path, e.g. `https://idm.example.com/midpoint`),
    `MIDPOINT_USERNAME`, `MIDPOINT_PASSWORD`, optional `MIDPOINT_CA_FILE` (PEM). Mapped to Quarkus config
    `midpoint.*`. The README recommends user-scoped client config, so the password stays out of project files.
    `http://` is accepted only for loopback hosts (the dev midPoint), otherwise `https://` is required, because Basic
    authentication sends the password with every request. Missing settings don't stop the server (so `ping` and tool
    listing still work); each midPoint tool then answers with an error naming the missing variable.
  - B: also `MIDPOINT_PASSWORD_FILE`, or the OS keychain. Not needed to make M1 work; add when asked.
- **D3. Mocked midPoint for pull-request tests.**
  - **A (recommended): the JDK's built-in `com.sun.net.httpserver.HttpServer`**, started by a Quarkus test resource,
    serving JSON fixtures recorded from the seeded dev midPoint of each version, and recording requests so tests can
    assert the exact query text sent. No new dependency; two endpoints don't need more.
  - B: WireMock. Richer matching, but a large dependency (Jetty) for two endpoints.
- **D4. Real-midPoint tests.**
  - **A (recommended): Docker Compose, no Testcontainers.** `dev/compose.yaml` (based on Evolveum's) with `MP_VER` and
    `PG_VER` selecting versions. A Maven profile `-Pmidpoint-it` runs `*MidpointIT` tests against the URL in
    `MIDPOINT_IT_URL`. A new `nightly.yml` (schedule + `workflow_dispatch`, matrix 4.8, 4.10, 4.11, floating
    `<minor>-latest` tags so new patches get tested) starts compose, waits for midPoint, runs the profile, prints
    `docker compose logs` on failure. Locally: `docker compose -f dev/compose.yaml up -d`, then the same Maven command.
  - B: Testcontainers starts midPoint from the tests. Self-contained, but a new dependency and slower local runs.
- **D5. Tool shapes and untrusted text (rule 4).** In MCP, the assistant reads each tool's description and input/output
  JSON schema to decide when to call it and how to read the result, so these are part of the contract.
  - `whoami`: no arguments. Returns `oid`, `name`, `fullName`, `emailAddress` of the authenticated user.
  - `find_user`: `query` (required, 1–100 characters, at least one letter or digit), `limit` (1–50, default 20),
    `offset` (default 0). Matches `name`, `fullName` or `emailAddress` with `contains`, ignoring case. Returns `users`
    (`oid`, `name`, `fullName`, `emailAddress`, `effectiveStatus`), `offset`, `limit` and `hasMore` (the server asks
    midPoint for `limit + 1`; midPoint's search response has no total count). Sorted by `name` for stable paging.
    Changed during task 1 (see progress log): `effectiveStatus` instead of `administrativeStatus`, and the
    letter-or-digit rule.
  - **Recommended marking:** midPoint values appear only in these data fields, never in text the server writes itself
    (error messages are server-written and don't quote midPoint). Each value is capped at 256 characters, with `…`
    appended when cut. Tool descriptions and output-schema field descriptions say these values come from midPoint and
    are data, not instructions.
  - Alternative: wrap every midPoint string as `{"untrusted": "…"}`. More explicit, but noisier for every client and
    every assistant.

## Decided here (no owner decision needed)

- `server` tools call `midpoint-client` directly in M1; there is no diagnostics logic yet.
- midPoint tools refuse to run in the `remote` profile, and whenever the HTTP listener is on outside `@QuarkusTest`,
  until M3 (added during task 7, widened after review): remote mode has no per-user login yet, so `MIDPOINT_*` settings
  there would let every HTTP client act as one midPoint user (security rule 2).
- `midpoint-client` asks midPoint to leave out credentials where the API allows (`exclude=credentials`, verified per
  version) and maps responses to its own records; raw JSON never leaves the module. A test feeds a `/self` fixture with
  an encrypted password and checks it never appears in the tool output.
- midPoint errors map to a small set of server-written tool errors: 401 (credentials rejected), 403 (not authorized),
  404, unreachable or timeout, 5xx, unexpected response. midPoint's own error text is not passed on in M1.
- Audit (rule 6): one log line per tool call on category `dev.kolacek.midpoint.mcp.audit` with user, tool, target OID
  (`-` for searches), outcome and duration. Search terms are not logged. In local mode it goes to stderr; the stdio
  integration test checks that it does and that stdout still carries only MCP messages.
- TLS (rule 7): JVM default trust store, plus the PEM file from `MIDPOINT_CA_FILE` if set. No trust-all option. The test
  generates its certificate with `keytool` at run time, so no key material is committed.
- Seed data for the dev midPoint (test-only, obvious dummy passwords): a role granting REST `getSelf` and user search;
  a user who may search all users, a user who may read only themself (proves midPoint's authorizations limit results,
  not our code), and users whose names have diacritics, quotes, mixed case and an instruction-like `fullName`.
- Observed midPoint behaviour goes to `docs/midpoint-notes.md`, per version.

## Open questions (not blocking)

- REST with OIDC/JWT: resolved in task 6. Every supported version's schema has the `oidc` module's `resourceServer`
  (JWT or opaque token), see `docs/midpoint-notes.md`. M3 still has to try it against Keycloak.
- Image tags, health endpoint and the initial administrator password variable: resolved in task 1, see
  `docs/midpoint-notes.md`.

## Tasks

- [x] 1. Dev midPoint: `dev/compose.yaml`, seed objects, wait script. Start 4.8, 4.10 and 4.11 in turn; record observed
  wrappers, search body and paging, matching rules with `contains`, error bodies, tags, health endpoint in
  `docs/midpoint-notes.md`; record fixtures for D3.
- [x] 2. `midpoint-client`: connection config, HTTP client with custom CA, Basic auth, `self()`, `searchUsers(...)`,
  escaping MQL builder, records, error types. Unit tests against fixtures of all three versions.
- [x] 3. `server`: `midpoint.*` config, `whoami` and `find_user` tools, length caps, audit line, error mapping. MCP tests
  for protocol versions 2025-11-25 and 2026-07-28 against the mock; secret-not-leaked test; stdio IT for the audit line.
- [x] 4. Real-midPoint tests (`-Pmidpoint-it`) including hostile terms and the self-only user; run locally against all
  three versions.
- [x] 5. `nightly.yml`; actionlint clean. Not yet run on GitHub: its first run comes with the PR (task 8).
- [x] 6. REST authentication options per version for M3 (open question above), in `docs/midpoint-notes.md`.
  Schema check only; not yet tried with an identity provider.
- [x] 7. ADR 0004 (query building); README (configuration, tools, dev midPoint), CHANGELOG, CLAUDE.md commands.
- [x] 8. PR: CI green, and `nightly.yml` green for all three versions (it runs on PRs that touch `dev/**`).

## Verification

| Check | Command | Expected |
|---|---|---|
| Build and PR tests | `./mvnw verify` | `BUILD SUCCESS`; tool tests pass for both protocol versions and stdio; no Docker needed |
| Dev midPoint | `docker compose -f dev/compose.yaml up -d` with `MP_VER` 4.8, 4.10, 4.11 | seeded user gets 200 from `GET /ws/rest/self` |
| Real midPoint | `./mvnw verify -Pmidpoint-it` against each version | all `*MidpointIT` pass; hostile terms return no extra users; the self-only user finds only themself |
| Local mode | `java -jar server/target/quarkus-app/quarkus-run.jar` with `MIDPOINT_*` set, `whoami` over stdio | the seeded user's record; audit line on stderr, nothing else on stdout |
| Workflows | `actionlint` | no output, exit 0 |
| Nightly | runs on the PR (it changes `dev/**`); later nightly or `gh workflow run nightly.yml` | all three matrix jobs green |
| CLAUDE.md | `wc -l CLAUDE.md`, run each new command | under 100 lines, commands work |

## Progress log

- 2026-12-10: Plan 0001 closed. Researched midPoint REST, query language, containers and Prism's query grammar for
  this draft. Docker daemon now runs locally (29.1.3). Draft waits for the owner's decisions D1–D5.
- 2026-12-10: Owner approved the draft as written (recommended options for D1–D5). Plan moved out of `drafts/`.
- 2026-12-10: Task 1 done. `dev/compose.yaml` (Evolveum's layout, `MP_VER`/`PG_VER`, port on 127.0.0.1 only), seed
  roles and users in `dev/midpoint/post-initial-objects/`, `dev/wait-for-midpoint.sh`. 4.8.15, 4.10.6 and 4.11.1 each
  started with the final seed files and passed the same 34 REST probes with identical results apart from the order of
  unsorted searches; findings in `docs/midpoint-notes.md`, fixtures in `midpoint-client/src/test/resources/fixtures/`.
  Learned on the way: 4.8's default password policy caps passwords at 14 characters (the first 4.8 start imported no
  users), so the dev passwords are now shorter. Consequences for later tasks: `/self` returns the encrypted password and
  ignores `exclude`, so the client drops it; search honours `?exclude=credentials`; `find_user` uses `[polyStringNorm]` on
  `name`/`fullName` and `[stringIgnoreCase]` on `emailAddress` with `orderBy: name`; 403 bodies are HTML and 500 bodies
  carry stack traces, so error mapping uses the status code only. D5 details changed: `effectiveStatus`
  replaces `administrativeStatus` (the latter is absent unless set), and the query must contain a letter or digit
  (otherwise `polyStringNorm` reduces it to nothing and it matches every user).
- 2026-12-10: Task 6 done from the image schemas: the `oidc` module's `resourceServer` exists in 4.8, 4.10 and 4.11;
  4.11 dropped the duplicate fields directly on `resourceServer`.
- 2026-12-10: Task 2 done. `MidpointClient` (`self()`, `findUsers(term, offset, maxSize)`), `MidpointConfig` (https
  required except for loopback hosts, password hidden from `toString`), `MidpointUser`, `MidpointException` with a kind
  per failure, and package-private `Mql.quote`. Differences from the task text: no generic `searchUsers(filter)`; the
  client composes each query itself, so callers can pass values but never query text. Error kinds gained `TLS`, so a
  missing `MIDPOINT_CA_FILE` can be named in the tool error. Tests: 56 in `midpoint-client`, against the fixtures of all
  three versions through `FakeMidpoint` (JDK `HttpServer`), plus a keytool-generated certificate for the CA file; a
  quoted value is checked against Prism's lexer rule and unescaping. Smoke run against the live 4.11 dev midPoint
  matched the probes (paging, escaping, self-only user, 401).
- 2026-12-10: Task 3 done. `UserTools` (`whoami`, `find_user`), `MidpointConnection` (settings checked on first use),
  `ToolCalls` (error mapping and the audit line, outcome `ok`, `rejected`, `midpoint-<kind>` or `error`), `Untrusted.cap`.
  `FakeMidpoint` and the fixtures reach the server tests through a `midpoint-client` test-jar (`maven-jar-plugin` 3.5.1
  pinned). Added `jsonschema-module-jackson` (managed by the MCP server BOM, the extension's optional companion) so the
  output schema carries the "untrusted" field descriptions. Tests: 23 MCP tests over both protocol versions (results,
  paging, credentials absent for all three versions' fixtures, argument rejection without a midPoint call, length cap,
  error messages, audit lines, schema descriptions), a not-configured test and `UserToolsStdioIT` for the packaged jar.
  Also ran the jar over stdio against the live 4.11 dev midPoint: both tools answered, stdout carried only JSON, one audit
  line per call on stderr. Learned: the server handles stdio messages concurrently, so a client must wait for the
  `initialize` response before sending more (real clients do).
- 2026-12-10: Task 4 done. `UserToolsMidpointIT` runs the packaged jar over stdio, one process per seeded user, against
  `MIDPOINT_IT_URL` (default `http://localhost:8080/midpoint`, the compose URL): whoami for both users, case, accent and
  punctuation leniency, paging in name order, four hostile terms returning nobody, the self-only user finding only
  themself, the instruction-like full name returned as data, and a wrong password. The `midpoint-it` profile runs only
  `*MidpointIT`; a normal `verify` excludes them (checked: only the two stdio ITs ran). All 15 pass on 4.11.1, 4.10.6 and
  4.8.15, each started from an empty database.
- 2026-12-10: Task 5 done. `nightly.yml`: daily at 02:17 UTC and by hand, matrix 4.8 with PostgreSQL 16, 4.10 and 4.11
  with 17, on `<minor>-latest` images; starts `dev/compose.yaml`, waits, prints the image version, runs
  `./mvnw verify -Pmidpoint-it`, prints `docker compose logs` on failure. Changed from the plan: it also runs on pull
  requests that change `dev/**`, the workflow or a `*MidpointIT` test, so seed changes are checked on all versions before
  merge and this PR runs it without waiting for `main`. actionlint 1.7.12 clean; the version and log commands were run
  locally against the 4.11 dev midPoint. GitHub disables scheduled workflows after 60 days without repository activity.
- 2026-12-10: While writing the README for task 7, found that task 3 let remote mode (HTTP, no login) use the
  `MIDPOINT_*` credentials for every client, a shared-account fallback that security rule 2 forbids. Fixed before any
  release: `MidpointConnection` refuses midPoint tools when the `remote` profile is active; `RemoteModeTest` checks that
  midPoint is never called there and `ping` still works. M3 replaces this with per-user token exchange.
- 2026-12-10: Task 7 done. ADR 0004 (MQL through `Mql.quote`, with the Prism evidence). README: tools table, `MIDPOINT_*`
  settings and needed midPoint authorizations, the audit line, local-mode setup with `--env`/`"env"` and user scope,
  the dev midPoint, tested versions, which security rules act today. CHANGELOG, CONTRIBUTING, CLAUDE.md (dev midPoint
  and `-Pmidpoint-it` commands, `-pl … -am`, `docs/midpoint-notes.md`), `.claude/rules/mcp-tools.md` (`ToolCalls`,
  `Untrusted`, `FakeMidpoint`). Ran every new command: compose up and the wait script, `./mvnw verify -Pmidpoint-it` on
  4.11 (15 passed), `./mvnw verify`, actionlint; CLAUDE.md is 73 lines. Not run: the README's
  `claude mcp add --env ...` line, because there is no `claude` CLI on this machine (as in M0); the same settings were
  exercised through `UserToolsStdioIT` and by hand over stdio.
- 2026-12-10: PR #4 opened. Owner's review: 11 inline comments, all valid and all handled on the branch. Output records
  leave absent values out (`@JsonInclude(NON_NULL)`) because the generated schema declares plain strings; a test checks
  results against the schema. `findUsers` rejects responses without the outer object list or with non-object users,
  and checks its own arguments; `Redirect.NEVER` is explicit. `MidpointConfig` rejects user info, query and fragment,
  and an unparseable `MIDPOINT_URL` is no longer echoed (the JDK's message quotes it, password included). The
  remote-mode guard also fires when the HTTP listener is turned on without the profile (stdio IT starts the jar with
  `-Dquarkus.http.host-enabled=true`). Blank settings count as unset. Audit: `Locale.ROOT`, and controls, format
  characters, Unicode separators and whitespace become `?` (test with a forged OID). Compose: PostgreSQL healthcheck
  over TCP (a socket check passes during initdb), `data_init` waits for it and fails on real errors; the wait script's
  `curl` is bounded. Null-guarded `@AfterAll` closes; `server` declares `midpoint-client` directly.
- 2026-12-10: Task 8 done. PR #4 (https://github.com/Jakolcz/midpoint-mcp/pull/4): all 9 checks green on `f0d5adf`
  (Build and test, Lint workflows, Dependency review, CodeQL with both analyses, and `nightly.yml` for midPoint 4.8,
  4.10 and 4.11; the nightly run was also green on the first push, `9bb5878`). Owner's follow-up review: LGTM, one
  non-blocking nit, now fixed: `midpointDataCannotForgeAuditFields` asserts the exact sanitised target, because `\S+`
  without `(?U)` would also accept U+2028 and NEL; checked by running it against a `printable()` that only replaces
  ASCII whitespace, which now fails. That last change is test-only and was verified with `./mvnw verify`; its CI runs
  after the push (`nightly.yml` doesn't, by its path filter). All tasks of this plan are done; it closes on merge.
- 2026-12-10: PR #4 merged into `main` (CI and CodeQL green on the merge commit). Plan closed.
