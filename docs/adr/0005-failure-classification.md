# ADR 0005: Classifying provisioning failures with an ordered rule table

Status: accepted (2026-12-10)

## Context

`explain_provisioning_failure` gives each failure a category. The brief requires the classification to be
deterministic, with "unknown" as a valid result and never a guess presented as a cause; the assistant does the
reasoning, the server returns evidence. Plan 0003 (D3) chose an ordered rule table over structured fields only.

What midPoint stores for the four seeded failures, observed on 4.8.15, 4.10.6 and 4.11.1 (details in
[docs/midpoint-notes.md](../midpoint-notes.md)):

- Wrong credentials and an unreachable server leave the same structure: the resource marked `down`, the account add
  kept as a pending `retry`, a `conceived` shadow and an `in_progress` record on it. Only the message tells them apart
  (`invalidCredentials:  (49)` versus `Connection refused`).
- A duplicate account leaves a `fatal_error` record on the user naming the resource and the account; the message
  carries ConnId's `AlreadyExistsException` and LDAP's `entryAlreadyExists`.
- A broken mapping leaves a `fatal_error` record from the task, without a resource; the message differs by script
  engine (Groovy "Division by zero in … expression in mapping …", MEL "evaluation error at … expression in mapping …").
- Messages differ in details between versions (connector name and version, `ACCOUNT` or `account`), not in the
  fragments above.

## Decision

- `diagnostics` groups a user's failed records, unfinished or failed pending operations, account state and resource
  state into one finding per resource (one more for failures recorded without a resource).
- `Rules` holds an ordered list. Each rule needs a structural fact and a message containing one of its fragments:

  | Rule | Category | Structural fact | Fragments |
  |---|---|---|---|
  | `account-already-exists` | `account_already_exists` | a fatal or partial error record | `AlreadyExistsException`, `entryAlreadyExists` |
  | `credentials-rejected` | `credentials_rejected` | an in-progress record, a pending retry or the resource marked down | `invalidCredentials` |
  | `target-unreachable` | `target_unreachable` | as above | `Connection refused`, `ERR_04110_CANNOT_CONNECT_TO_SERVER` |
  | `mapping-error` | `mapping_error` | a fatal or partial error record | `expression in mapping` |

  The first rule that matches sets the category; no match is `unknown`. Fragments are matched case-sensitively and only
  in message fields (record messages and the resource's availability message).
- Only the current state (the resource's availability, the accounts and their pending operations) and the newest
  failure record decide. Older records stay in the evidence but can't set the category, so an old duplicate-account
  failure doesn't hide a newer outage, and a condition and a fragment can't come from two unrelated records. (Added
  after review of PR #7.)
- Every finding carries all gathered facts, current state first and records newest first, so a cut drops only old
  history; it marks those the matching rule used, so the assistant and a person can check the category.
- A fragment is added only together with a recorded fixture that shows it, and tests on every supported version.

## Alternatives

- **Structured fields only** (D3 option B): can't tell wrong credentials from an unreachable server, so both would be
  `unknown`.
- **Looser patterns** (case-insensitive words like "credentials", "refused", or exception classes not yet observed):
  would cover more connectors, but match messages nobody has checked, which is a guess.

## Consequences

- The fragments come from the LDAP connector. Other connectors (AD, CSV, database, scripted) word their errors
  differently, so their failures come back `unknown` with full evidence until a fixture shows their messages and a
  fragment is added. That is the intended failure mode: unknown, not wrong.
- A midPoint or connector release that rewords a message turns that category into `unknown`; the nightly
  `ProvisioningToolsMidpointIT` on 4.8, 4.10 and 4.11 shows it the next morning.
- The structural condition keeps a fragment from deciding alone: an `invalidCredentials` message on a plain fatal
  error with the resource up is `unknown` (`RulesTest`).
