# 0003: Provisioning diagnosis

Status: in progress
Next step: task 1, the dev setup with the LDAP container, resources, seeded users and `dev/seed-failures.sh`.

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
- What each failure leaves behind, per version, goes to `docs/midpoint-notes.md`.

## Open questions (not blocking)

- Whether midPoint keeps a shadow (and which state) after a failed add of a duplicate account, and whether its
  discovery links the existing entry. Task 1 answers it; the `ldap-main` correlation is set so that it doesn't link.
- How much of `operation/executionResult` survives the reduction, and whether it names the exception. Task 1.

## Tasks

- [ ] 1. Dev setup: LDAP container, three resources, seeded users and secrets, `dev/seed-failures.sh`. Start 4.8, 4.10
  and 4.11 in turn; record per failure what midPoint stores (user and shadow `operationExecution`, pending operations,
  shadow and resource state, messages), `noFetch` behaviour, audit REST on 4.8 and 4.10, the `operationExecution`
  filters, which `exclude` options are honoured, and the authorizations needed. Record fixtures.
- [ ] 2. `midpoint-client`: user detail, shadow (`noFetch`), resource state, users with failed operations since a time;
  records without secrets. Unit tests against the fixtures of all three versions.
- [ ] 3. `diagnostics`: evidence gathering and the rule table; tests per failure and version, plus `unknown` cases.
- [ ] 4. `server`: the four tools, MCP tests for protocol versions 2025-11-25 and 2026-07-28 against the mock, output
  schema test, audit lines, error mapping.
- [ ] 5. Secret-leak test (D5) against the mock; the real-midPoint variant in task 6.
- [ ] 6. Real-midPoint tests (`*MidpointIT`) for each failure, the healthy user and the self-only user, on all three
  versions; nightly updated; actionlint clean.
- [ ] 7. ADR 0005 (classification); README (tools, authorizations, dev setup), CHANGELOG, `docs/midpoint-notes.md`,
  CLAUDE.md commands.
- [ ] 8. PR: CI green, and the nightly green for all three versions.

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
