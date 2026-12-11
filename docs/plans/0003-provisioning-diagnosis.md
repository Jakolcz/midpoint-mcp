# 0003: Provisioning diagnosis

Status: done
Next step: none; M3 (remote mode) continues in plan 0004.

## Goal

Milestone M2 from [docs/brief.md](../brief.md): in local mode the assistant can show a user's access and accounts,
list recent provisioning errors, and explain one failure. The explanation is evidence plus a deterministic category;
"unknown" is a valid answer. The dev midPoint is seeded with four realistic failures (target system down, wrong
credentials, duplicate account, broken mapping) on 4.8, 4.10 and 4.11, and a test proves that seeded secrets never
appear in any tool's output. This is the first code in `diagnostics`.

## Out of scope

- Remote mode (M3). midPoint tools stay local-only.
- Anything that contacts a target system: shadows are read with `noFetch`, and there is no "test resource" call (it
  writes the resource's operational state, so it is not read-only).
- Audit records: midPoint REST has no endpoint for them (see evidence). Reading them through `/rpc/executeScript`
  needs a scripting authorization that can also write, so it is not used.
- Focus types other than users, task results (reconciliation and import errors), cases and manual resources.
- Suggesting fixes. The server returns evidence and a category; the assistant explains.

## Evidence gathered (2026-12-10)

- **Schema** (`common-core-3.xsd`, `common-provisioning-3.xsd` from each image). Same in 4.8, 4.10 and 4.11 for:
  - `operationExecution` on every object, focus and shadow: `recordType` (simple, complex), `timestamp`, `status`,
    `message`, `operation` (list of `objectOid`, `objectDelta`, `executionResult`, `objectName`, `resourceOid`,
    `resourceName`, `shadowKind`, `shadowIntent`), `initiatorRef`, `taskRef`, `activityPath`, `channel`,
    `requestIdentifier`; 4.10+ adds `taskRunIdentifier`. The schema says `operation` is stored reduced (modifications
    and result children removed); how much remains must be observed.
  - Status values (`OperationResultStatusType`): success, warning, partial_error, fatal_error, handled_error,
    not_applicable, in_progress, unknown.
  - Shadow: `resourceRef`, `kind`, `intent`, `objectClass`, `exists`, `dead`, `shadowLifecycleState` (proposed,
    conceived, gestating, live, reaping, corpse, tombstone), `synchronizationSituation` (linked, unlinked, unmatched,
    disputed, deleted), `pendingOperation` (`type` manual/retry/asynchronous, `delta`, request/start/last-attempt/
    completion timestamps, `executionStatus` requested/executionPending/executing/completed, `resultStatus`,
    `attemptNumber`), `attributes`, `credentials`. 4.10+ adds `associations`, `referenceAttributes`, `behavior` and
    `contentDescription` (the shadow rework in 4.9).
  - Resource: `operationalState` (`lastAvailabilityStatus` up/down/broken, `message`, `timestamp`, `nodeId`),
    `administrativeOperationalState`, `operationalStateHistory`, `connectorConfiguration`.
  - Fields that can carry secrets: `pendingOperation/delta`, `operation/objectDelta`, `executionResult`, shadow
    `credentials` and cached `attributes`, resource `connectorConfiguration`, user `credentials`.
- **REST**, probed on the 4.11 dev midPoint as administrator:
  - `GET /ws/rest/audit` answers 400 "Not suitable class found for rest type: audit". The 4.10 REST operations page lists
    no audit operation either. Still to check on 4.8 and 4.10.
  - `POST /users/search` accepts `operationExecution/status = "fatal_error"` and
    `operationExecution matches (status = "fatal_error" and timestamp > "…")` (200). No user had a failure yet, so
    whether they match correctly is not verified.
  - `POST /shadows/search?options=noFetch` without a resource in the filter: 500, "Resource not defined in a search
    query". With `options=raw` it answers 200. So shadows are read by OID from the user's `linkRef`, or searched one
    resource at a time.
  - Bundled connectors (4.11): LDAP and AD 4.0.0, CSV 2.10, DatabaseTable 1.5.3.0, plus manual and async ones.
- **LDAP server images** (Docker Hub, 2026-12-10): `osixia/openldap` 2.6.15 (v2 line, a breaking rewrite of the old
  1.5.0 image, updated 2026-11-23, 16 MB); `openidentityplatform/opendj` 5.2.0 (2026-10-21, about 185 MB);
  `389ds/dirsrv` 3.1 (last updated 2025-06). Bitnami's OpenLDAP image is no longer on Docker Hub.

## Decisions

Approved by the owner on 2026-12-10 with the recommended option for each of D1–D6.

- **D1. Seeded target system.**
  - **A (recommended): one OpenLDAP container** (`osixia/openldap:2.6`) in `dev/compose.yaml`, and three LDAP resources
    in midPoint, each failing deterministically without stopping containers:
    - `ldap-main`, working. Seeded users: one healthy account; one whose account name collides with an entry that is
      pre-loaded in LDAP and not linked (duplicate account); one whose assignment carries an outbound mapping with a
      script that throws (broken mapping).
    - `ldap-badcreds`, the same server with a wrong bind password (wrong credentials).
    - `ldap-down`, a port where nothing listens (target system down).
    LDAP is the most common target, and its connector is bundled in every supported version.
    Changed in task 1 (see progress log): both broken resources start with working settings and the seed script breaks
    them once midPoint has their schema; the broken mapping happens in a recompute task.
  - B: OpenDJ (`openidentityplatform/opendj`), Evolveum's long-time test directory. About ten times bigger, slower start.
  - C: no new container: the DatabaseTable connector against a table in the existing PostgreSQL. Covers all four
    failures, but databases are a rarer target, and whether the connector sees the JDBC driver is unverified.
- **D2. Tools.** In MCP the assistant chooses tools by their description and schemas, so names and shapes are part of
  the contract. All take OIDs from `find_user` or from each other; lists are paginated (`limit`, `offset`, `hasMore`).
  - `get_user_access`: `userOid`, `limit` (1–100, default 50), `offset`. One list of the user's effective access from
    `roleMembershipRef` (direct and indirect roles, orgs, archetypes, services) plus directly assigned resource
    constructions: target OID, type, name, relation, `direct` (true when assigned directly) and, for direct
    assignments, the assignment's effective status and validity dates. Sorted by type, then name.
  - `list_user_accounts`: `userOid`, `limit` (1–50, default 20), `offset`. The user's shadows from `linkRef`, read with
    `noFetch`: shadow OID and name, resource OID and name, kind, intent, `exists`, `dead`, lifecycle state, situation,
    pending operations (type, execution status, result status, attempts, last attempt; never the delta), and the latest
    `operationExecution` status and timestamp. No attributes.
  - `list_provisioning_errors`: `days` (1–90, default 7), `limit` (1–50, default 20), `offset`. Users with
    `operationExecution` records of status fatal_error or partial_error newer than `days` (whether handled_error and
    in_progress belong here is decided by what task 1 observes), sorted by name: user OID and name, and per record
    the timestamp, status, resource OID and name, and message. The description says midPoint keeps only recent records
    per object, so older failures may be gone.
    Settled by task 1: failures kept for retry (wrong credentials, target down) leave nothing on the user, only an
    `in_progress` record and a pending operation on the shadow. So the tool finds users with a fatal_error or
    partial_error record of their own, or an in_progress, fatal_error or partial_error record on a linked shadow, in
    one user search (`linkRef/@ matches (…)` works on all versions), and lists records from both.
  - `explain_provisioning_failure`: `userOid`, optional `resourceOid`. Gathers the evidence for that user (all
    resources, or one) and returns findings, each with `category`, the rule that matched, and the evidence items it
    used (source, field, value, timestamp). No recorded failure gives an empty list, not an error.
  - midPoint text (names, messages) goes only into data fields, as in M1: names capped at 256 characters, messages at
    1000, with `…` when cut.
  - Alternative: fold `list_user_accounts` into `get_user_access` (fewer tools, but two lists in one page window).
- **D3. Classification** (in `diagnostics`).
  - **A (recommended): an ordered rule table.** Rules on structured fields come first (resource availability, pending
    operation type and status, shadow situation and state, operation status), then exact message fragments observed
    in task 1 for each version. First match wins; nothing matches gives `unknown`. Categories: `target_unreachable`,
    `credentials_rejected`, `account_already_exists`, `mapping_error`, `unknown`. Each rule is tested against the
    fixtures of every version, and a fixture that matches no rule is a test failure unless marked as expected
    `unknown`. Recorded as ADR 0005.
  - B: structured fields only, no message matching. Immune to message changes between versions, but task 1 may show
    that wrong credentials and an unreachable host leave the same structured trace (for example both `down`); those
    would then all be `unknown`.
- **D4. Evidence sources.**
  - **A (recommended): object records only.** The user (`operationExecution`, `linkRef`, `roleMembershipRef`,
    assignments), linked shadows read with `noFetch` (their `operationExecution`, pending operations and state), and
    resource state (name, availability, administrative state). Needs REST `#getObject` and model `#read` on users,
    shadows and resources; the README lists them.
  - B: also task results (`GET /tasks/{oid}`) behind the records' `taskRef`, which adds reconciliation and import
    failures. More to map and more secrets to keep out; could come after M2.
- **D5. Secret-leak test.**
  - **A (recommended):** seed a distinct marker secret everywhere midPoint keeps one: passwords of the failure users
    (they flow into account deltas and pending operations), the bind passwords of all three resources (connector
    configuration), a security-question answer, and an LDAP `userPassword` if the shadow caches it. One test calls
    every tool for every seeded user and resource and asserts that no marker appears in any result or log line, and
    no `encryptedData`, `cipherValue`, `hashedData` or `clearValue` value from the raw responses either. It runs
    against the mock and the recorded fixtures (which carry the encrypted forms) on every pull request, and against
    the real midPoint nightly.
  - B: real midPoint only. Simpler, but a leak would show up a day after merge instead of in the pull request.
- **D6. Seeding the failures.**
  - **A (recommended): post-initial objects plus a seed script.** Resources and users are imported as in M1; then
    `dev/seed-failures.sh` (run after `wait-for-midpoint.sh`, as administrator over REST) recomputes the failure users,
    so provisioning happens once midPoint and LDAP are both up and every version follows the same path. Local
    instructions and the nightly gain that one step.
    As built in task 1: the script tests both broken resources while they still work (so midPoint keeps their schema),
    then changes `ldap-down`'s port to one where nothing listens and `ldap-badcreds`'s bind password, then assigns the
    LDAP roles. The broken-mapping role is added with `raw` (as if the role broke after it was assigned) and a recompute
    task processes that user.
  - B: rely on provisioning during the import of post-initial objects. No script, but whether that import provisions
    is unverified, and it races the LDAP container's start.

## Decided here (no owner decision needed)

- Every shadow read uses `noFetch`; task 1 verifies per version that such a read doesn't contact the resource
  (carried over from plan 0002). No resource test, no `raw`.
- `midpoint-client` gains reads for a user's detail, a shadow and a resource's state, mapped to its own records. The
  mapper never copies deltas, credentials, attributes, execution results or connector configuration, and requests ask
  midPoint to leave them out where it honours `exclude` (checked per version).
- `diagnostics` gathers evidence through `midpoint-client` and classifies; `server` only validates arguments and maps
  records, as the module rules say.
- The audit line's target OID is the `userOid`; `list_provisioning_errors` logs `-`.
- PR tests use `FakeMidpoint` with fixtures recorded from the seeded dev midPoint of each version, as in M1.
- Seed roles: `mcp-reader` gains REST `#getObject` and model `#read` on shadows and resources; `mcp-self` may read only
  its own user and shadows, which a real-midPoint test checks.
- The nightly starts the LDAP container and runs the seed script; its path filter gains the new files.
- Added in task 6: on midPoint 4.8 the connected user needs `authorization-model-3#search` on users and shadows for
  `list_provisioning_errors` (4.8 otherwise answers its search with nobody, silently). The seed roles have it, the
  README will say so, and when that search returns nobody while users with failed records of their own exist, the
  tool answers with an error naming the authorization instead of an empty list.
- What each failure leaves behind, per version, goes to `docs/midpoint-notes.md`.

## Open questions (not blocking)

- Answered in task 1 (details in `docs/midpoint-notes.md`): after a failed add of a duplicate account the existing entry
  gets an unlinked live shadow, and the user's record names the account (`objectName`) and resource; nothing links it.
  The record's `message` names the exception and the connector's error code; `executionResult` repeats it.

## Tasks

- [x] 1. Dev setup: LDAP container, three resources, seeded users and secrets, `dev/seed-failures.sh`. Start 4.8, 4.10
  and 4.11 in turn; record per failure what midPoint stores (user and shadow `operationExecution`, pending operations,
  shadow and resource state, messages), `noFetch` behaviour, audit REST on 4.8 and 4.10, the `operationExecution`
  filters, which `exclude` options are honoured, and the authorizations needed. Record fixtures.
- [x] 2. `midpoint-client`: user detail, shadow (`noFetch`), resource state, users with failed operations since a time;
  records without secrets. Unit tests against the fixtures of all three versions.
- [x] 3. `diagnostics`: evidence gathering and the rule table; tests per failure and version, plus `unknown` cases.
- [x] 4. `server`: the four tools, MCP tests for protocol versions 2025-11-25 and 2026-07-28 against the mock, output
  schema test, audit lines, error mapping.
- [x] 5. Secret-leak test (D5) against the mock; the real-midPoint variant in task 6.
- [x] 6. Real-midPoint tests (`*MidpointIT`) for each failure, the healthy user and the self-only user, on all three
  versions; nightly updated; actionlint clean.
- [x] 7. ADR 0005 (classification); README (tools, authorizations, dev setup), CHANGELOG, `docs/midpoint-notes.md`,
  CLAUDE.md commands.
- [x] 8. PR: CI green, and the nightly green for all three versions.

## Verification

| Check | Command | Expected |
|---|---|---|
| Build and PR tests | `./mvnw verify` | `BUILD SUCCESS`; tool and leak tests pass for both protocol versions; no Docker needed |
| Dev midPoint | `docker compose -f dev/compose.yaml up -d`, `dev/wait-for-midpoint.sh`, `dev/seed-failures.sh` with `MP_VER` 4.8, 4.10, 4.11 | each failure user has the recorded failure; the healthy user has an LDAP account |
| Real midPoint | `./mvnw verify -Pmidpoint-it` against each version | all `*MidpointIT` pass, each failure gets its category, the leak test finds no marker |
| Workflows | `actionlint` | no output, exit 0 |
| Nightly | runs on the PR (it changes `dev/**`) | all three matrix jobs green |

## Progress log

- 2026-12-10: Plan 0002 closed. Researched for this draft: schemas of all three images, the 4.11 dev midPoint's REST
  (audit, shadow and `operationExecution` searches, bundled connectors) and LDAP images. Draft waits for the owner's
  decisions D1–D6.
- 2026-12-10: Owner approved the draft with the recommended options for D1–D6. Plan moved out of `drafts/`.
- 2026-12-10: Task 1, first run on 4.11 changed the approach of D1 and D6 (same decisions: one LDAP container, three
  resources, no container stopped, a seed script). A resource that never worked has no schema, so midPoint rejected the
  whole change before provisioning: `ldap-badcreds` and `ldap-down` answered 502 and 250 and left nothing on the user
  (no record, no shadow; for 502 not even the assignment). A mapping that fails does the same (400, nothing stored),
  because records are written only when changes are executed. Real "server down" and "wrong password" failures hit
  resources that worked before, and failures nobody saw happen in tasks, which is what the assistant gets asked about.
  So both resources now start working and are broken afterwards, and the broken mapping runs in a recompute task.
  Also learned: 4.11 runs a script without `<language>` as MEL and by default refuses Groovy in objects an
  administrator created (expression profile `configuration`); 4.8 and 4.10 default to Groovy. Seed scripts name no
  language and use code valid in both.
- 2026-12-10: Task 1 done. `dev/compose.yaml` gains `osixia/openldap:2.6` (internal only, a pre-loaded entry for the
  duplicate); `030-ldap-resources.xml`, `040-ldap-roles.xml`, `050-ldap-users.xml` (marker secrets `Mkr.*`);
  `010-roles.xml` gains REST `#getObject`, shadow and resource reads (`mcp-self`: own shadows, resource state items
  only); `dev/seed-failures.sh`. On 4.8.15, 4.10.6 and 4.11.1, each from an empty database, all four failures left the
  same kind of evidence (table and messages in `docs/midpoint-notes.md`), fixtures recorded for each, and no cleartext
  marker appeared in any response. Verified: `noFetch` reads caused no LDAP search; `exclude` works for users, shadows
  and resources by OID; audit REST is 400 on all versions; `raw` needs `#rawOperation`, so tools don't use it. Two
  findings shape later tasks: 4.8 also keeps `success` records (filter by status), and retried failures leave nothing on
  the user (D2's `list_provisioning_errors` settled above). The M1 real-midPoint paging test now expects the new
  `ldap.*` users (it lists every seeded user); all 15 pass on all three versions, and `./mvnw verify` passes. Not done
  here: the nightly doesn't run the seed script yet (task 6), CLAUDE.md and README don't mention it yet (task 7).
- 2026-12-10: Task 2 done. `MidpointClient` gains `user(oid)`, `shadow(oid)` (`noFetch`), `resource(oid)` (state only)
  and `findUsersWithFailures(since, offset, maxSize)` (the one user search from task 1); records `UserDetail`,
  `Assignment`, `ObjectRef`, `OperationRecord`, `Shadow`, `ResourceState` hold no field that could carry a secret, and
  `Mapping` copies only named fields. Requests ask for `resolveNames` (names of roles, shadows and resources without
  extra reads; works on all versions) and exclude credentials, attributes, pending deltas and resource configuration.
  OIDs must match `[A-Za-z0-9_-]{1,64}` because they go into URL paths. Fixtures re-recorded on all three versions with
  the client's exact options and filter. 50 new tests (`MidpointClientProvisioningTest`), including one that maps every
  M2 fixture and checks that no `cipherValue` from the responses reaches a record; it failed on all versions when the
  mapping was changed to copy the connector configuration. `./mvnw verify` passes. Not built: a shadow search by name
  for the duplicate's unlinked shadow (its fixture is kept); task 3 adds it only if the classification needs it.
- 2026-12-10: Task 3 done. `Diagnostics.explain(userOid, resourceOid)` groups a user's failed records (own and linked
  shadows'), unfinished or failed pending operations and the state of each resource into one finding per resource (one
  more for failures midPoint recorded without a resource; `resourceOid` narrows to that resource but keeps those).
  `Diagnostics.recentFailures(since, offset, limit)` lists each user's failed records in the window for
  `list_provisioning_errors`. `Rules` is D3-A's ordered table: every rule needs a structural fact (a fatal or partial
  error record; or for the two connection rules a retry, an in-progress record or a resource marked down) and a message
  fragment observed in task 1; first match wins, else `unknown`. Structure comes first, but alone it can't separate
  wrong credentials from an unreachable server (task 1: identical traces), so the fragment decides. Unreadable shadows
  and resources are left out, not errors. Tests: each failure gets its category on all three versions, healthy users
  get no findings, plus the narrowing, unreadable objects, an unseen message (`unknown`), a fragment without its
  structural condition (`unknown`) and first-match order. Found on the way and fixed in `midpoint-client`: 4.10 and 4.11
  prefix reference keys in search results (`"t:oid"`, see `docs/midpoint-notes.md`), which the task 2 test had missed;
  it now checks the links and the task reference. `./mvnw verify` passes.
- 2026-12-10: Task 4 done. `ProvisioningTools`: `get_user_access` (memberships and direct assignments merged; `direct`,
  `effective`, assignment status and validity; resources assigned directly with kind and intent; paged with `total`),
  `list_user_accounts` (shadows behind the links, `noFetch`, sorted by name, unreadable ones left out but counted in
  `total`), `list_provisioning_errors` (`days` 1–90 on an injectable `Clock`, at most 20 records per user with
  `moreErrors`), `explain_provisioning_failure` (at most 20 findings and 40 facts each, `truncated`). Names capped at
  256, messages and evidence values at 1000 (`Untrusted.capMessage`). The 404 tool error now says the object may not
  exist, since a user OID can be wrong; it still names the context path. Tests: 35 in `ProvisioningToolsTest` through
  MCP (both protocol versions for every tool, each category on all three midPoint versions, argument rejection without
  a midPoint call, 404, audit lines with the user as target, schema conformance for every tool on every fixture, the
  untrusted marking and read-only annotations), and `RemoteModeTest` now covers all five midPoint tools. `./mvnw
  verify` passes.
- 2026-12-10: Task 5 done. `SecretLeakTest` calls every midPoint tool (whoami, find_user, list_provisioning_errors, and
  the three per-user tools for all six seeded users, explain also per resource) through MCP on the fixtures of each
  version, and checks every result, text content, tool error and every log record any logger wrote (with stack
  traces) for: each encrypted value and key name from the responses (18–22 per version: user passwords, the security
  answer, cached account passwords, pending deltas, bind passwords), the protected-value key names, the cleartext
  markers and the server's own password. Proved with two temporary mutations: the client copying a shadow's
  credentials into its name failed it on 4.10 and 4.11 (4.8 keeps no password in shadows, so nothing secret was
  copied there; `docs/midpoint-notes.md` corrected), and logging the server's password failed it on all three. D5's
  "LDAP userPassword if the shadow caches it" does not apply: no version caches it as an attribute.
- 2026-12-10: Task 6 done. `ProvisioningToolsMidpointIT` runs the packaged jar over stdio as `mcp.reader` and `mcp.self`:
  each failure's category, the healthy user (account live, no findings, role effective), an account waiting for a
  retry, `list_provisioning_errors` finding exactly the four failure users, the self-only user (403 for others, no
  errors listed, its own account and the resource state visible), and the leak check against real data (cleartext
  markers, protected-value keys, tool results and the processes' stderr). The nightly runs `dev/seed-failures.sh`
  after waiting for midPoint; actionlint clean. First run: all passed on 4.10.6 and 4.11.1 (also on a 4.11 seeded half
  an hour earlier), but on 4.8.15 `list_provisioning_errors` found nobody. Probing as `mcp.reader` showed 4.8 answers
  any search containing `linkRef/@` with nobody unless the user has `#search` on both `UserType` and `ShadowType`
  (details in `docs/midpoint-notes.md`). Fixed by granting it in the seed roles and guarding the tool (see "Decided
  here"); `anyUserWithOwnFailures` added to the client, `FakeMidpoint` can answer by request body for the guard's test.
  Then all 9 new and 15 M1 real-midPoint tests passed on 4.8.15, 4.10.6 and 4.11.1, each from an empty database, and
  `./mvnw verify` passes. The guard itself is tested against the mock only; real 4.8 was probed by hand.
- 2026-12-11: Task 7 done. ADR 0005 (the rule table, why structure alone wasn't enough, why no looser patterns, and that
  other connectors come back `unknown` until their messages are added). README: M2 status, the four tools, the rule
  table's limits, the needed midPoint authorizations (incl. 4.8's `#search` and the item-limited resource read), the
  seeded failures and `dev/seed-failures.sh`, the security notes now that shadows are read. CHANGELOG, CLAUDE.md (seed
  command; 74 lines), CONTRIBUTING, and `.claude/rules/mcp-tools.md` (new tools join `SecretLeakTest` and
  `RemoteModeTest`). `docs/midpoint-notes.md` was kept current in tasks 1 to 6. `./mvnw verify`, actionlint and a
  check of the edited docs' links pass. Not re-run today: the dev-midPoint commands (Docker Desktop was stopped); they
  are unchanged and ran many times in tasks 1 to 6. Still not run: `claude mcp add` (no `claude` CLI here).
- 2026-12-11: PR #7 opened; all 9 checks green (CI, CodeQL, dependency review, actionlint, nightly on 4.8, 4.10, 4.11).
  The owner's review left 14 inline comments, all valid and all handled. `get_user_access` pairs direct assignments
  and memberships by OID and relation (a missing relation is `default`), lists every direct assignment, and sorts by
  relation, kind and intent too. Both OID arguments are checked before any midPoint call (`MidpointClient.isOid`), so
  a resource name passed as `resourceOid` with spaces or dots is rejected; a name made only of letters, digits and
  hyphens still looks like an OID. Classification uses only the current state and the newest failure record, and
  evidence comes current state first, records newest first, so a cut keeps the deciding facts (ADR 0005 updated).
  `in_progress` counts as a failure only on shadows. References without an OID are skipped instead of throwing. An
  account name in the evidence comes only from its own resource's change. `ToolCalls.runFor` logs the checked target
  OID even when midPoint refuses (403). `recentFailures` reads shadows eight at a time on virtual threads and leaves
  out users whose failures are unreadable. `list_user_accounts` shows failed finished pending operations, like
  explain. Tests: `RemoteModeTest` covers `find_user` and checks that every tool but ping is listed; `SecretLeakTest`
  requires each call to succeed; the IT's stderr wait counts only its own calls; `dev/seed-failures.sh` matches
  responses in bash instead of piping into `head`/`grep -q` (SIGPIPE under pipefail). New tests for each fix; a
  mutation (classifying from all facts) fails the newest-failure test. `./mvnw verify` passes; the real-midPoint tests
  run on the PR's nightly (Docker Desktop is stopped on the dev machine).
- 2026-12-11: Review fixes pushed (`93100da`): all 9 checks green again, including the nightly with the changed seed
  script on 4.8, 4.10 and 4.11. Second review round: 4 comments, all valid and handled. Shadow reads shut the pool down
  with `shutdownNow()` so a failed read doesn't wait for the queued ones, and an `Error` from a read is rethrown as is.
  Status lookups are null-safe (`Diagnostics.in`; `Set.of(...).contains(null)` throws). A reference without an OID
  can't pair with another one in `get_user_access`. The 4.8 guard in `list_provisioning_errors` also requires that
  there is no further page, since an empty first page can now mean its users' failures were unreadable. Tests for
  each except the shutdown (timing); mutations of the guard and of the null-safe lookup each fail their test.
- 2026-12-11: Second-round fixes pushed (`8db487c`): all 9 checks green, including the nightly on 4.8, 4.10 and 4.11.
  PR #7 merged into `main` (`d3bb6d2`; CI and CodeQL green on the merge commit). Plan closed.
