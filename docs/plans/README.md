# Plans

One file per milestone or larger feature, named `NNNN-short-name.md`. Small fixes don't need one.
Plan mode saves drafts to `drafts/` (ignored in git); an approved draft becomes a numbered plan.

| Plan | Status | Summary |
|---|---|---|
| [0001 Foundation](0001-foundation.md) | done | M0: repository, Maven skeleton, `ping` tool over stdio and HTTP, CI, Claude Code config |
| [0002 First real tools, local mode](0002-first-tools.md) | done | `whoami` and `find_user` against a real midPoint, dev midPoint in Docker Compose, mocked-API tests on PRs, nightly real-midPoint tests per version |
| [0003 Provisioning diagnosis](0003-provisioning-diagnosis.md) | done | User's access and accounts, recent provisioning errors, explain one failure; seeded failures; secret-leak test |
| [0004 Remote mode](0004-remote-mode.md) | done | HTTP with OIDC login and token exchange, tested with Keycloak and both MCP protocol versions |
| [0005 Distribution](0005-distribution.md) | in progress | Container image, Helm chart, local install, release workflow with SBOM and provenance, admin guide |

## Working with plans

- Status is one of: draft, approved, in progress, done, abandoned. "Next step" names the single next thing to do.
- Tick a task and update "Next step" in the same commit as the work, and only after the task's verification passed.
  If something is skipped or failing, the plan says so.
- If the approach changes, update the plan first, then the code.
- `/continue-plan` reads this index, the active plan and recent commits, reports where things stand, and continues.
