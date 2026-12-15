# midpoint-mcp

Read-only MCP server that lets AI assistants answer questions about a company's midPoint, first of all
"why did provisioning fail for this user?". Companies run it next to their own midPoint.
Two modes from one artifact: **local** (stdio, user's own midPoint credentials) and **remote** (Streamable HTTP, OIDC).
The server never calls an AI model: it returns structured evidence, classification is deterministic, "unknown" is valid.
Full brief: `docs/brief.md`. Decisions: `docs/adr/`.

## Commands

JDK 25 must be `JAVA_HOME` and the `java` on `PATH`. On Windows use `mvnw.cmd` in PowerShell, `./mvnw` in Git Bash.

| What | Command |
|---|---|
| Full build: format check, tests, stdio integration test | `./mvnw verify` |
| Unit and MCP-over-HTTP tests only | `./mvnw test` |
| Fix formatting (palantir-java-format) | `./mvnw spotless:apply` |
| Run local mode (stdio; waits for MCP messages) | `java -jar server/target/quarkus-app/quarkus-run.jar` |
| Run remote mode (HTTP on :8080/mcp, OIDC login; needs `MCP_PUBLIC_URL`, `OIDC_*`, see README) | `java -Dquarkus.profile=remote -jar server/target/quarkus-app/quarkus-run.jar` |
| Build the image (after `verify`) | `docker build -t midpoint-mcp server` |
| Smoke-test the jar or the image over stdio | `dev/smoke-stdio.sh docker run -i --rm midpoint-mcp` |
| Lint and validate the Helm chart (needs helm, Docker) | `dev/check-chart.sh` |
| Install the chart into a running kind cluster | `KIND_CLUSTER=kind dev/kind-chart-test.sh midpoint-mcp:latest` |
| Lint workflows | `actionlint` |
| Start the dev midPoint and Keycloak (4.11; `MP_VER=4.10`, or `MP_VER=4.8 PG_VER=16`) | `docker compose -f dev/compose.yaml up -d`, then `dev/wait-for-midpoint.sh` |
| Seed the provisioning failures (once per fresh dev midPoint) | `dev/seed-failures.sh` |
| Real-midPoint tests, local and remote mode (need the seeded dev stack) | `./mvnw verify -Pmidpoint-it` |
| Stop the dev midPoint and delete its data | `docker compose -f dev/compose.yaml down -v` |

Build one module with `-pl <module> -am`: without `-am` Maven looks for the other modules in remote repositories.

## Modules

| Module | Role | Rule |
|---|---|---|
| `midpoint-client` | midPoint REST client (`java.net.http` + Jackson) | plain Java, no Quarkus |
| `diagnostics` | gathers evidence, classifies provisioning failures | plain Java, depends on `midpoint-client` only |
| `server` | Quarkus app: MCP tools, transports, login, config | thin; logic belongs in `diagnostics` |

The Helm chart for remote mode is in `charts/midpoint-mcp`; releases run from a tag (`docs/releasing.md`, ADR 0007).

Mode switching lives in `server/src/main/resources/application.properties` (see ADR 0003).

## Security rules (every milestone)

1. Read-only: no tool creates, changes or deletes anything. Shadows are read with `noFetch` unless a tool documents why not.
2. Users act as themselves. Remote mode validates the token incl. audience and exchanges it; never forward it, never fall
   back to an admin account. Service account + `Switch-To-Principal` only as explicit opt-in. HTTP without the remote
   profile's login refuses midPoint tools.
3. Every tool returns a dedicated record, never raw midPoint JSON. Passwords, encrypted values, security answers and
   connector configuration secrets never leave the server.
4. midPoint text (names, descriptions, errors) is untrusted: return it as marked data with length limits. Paginate lists.
5. Build midPoint queries with the escaping builder; never concatenate tool arguments into a query.
6. Log one line per tool call (user, tool, target OID, outcome). Never log tokens, passwords or bodies.
   In stdio mode nothing but MCP messages may reach stdout.
7. TLS verification stays on; custom CA through configuration.

Never weaken a test or a security rule to make something pass: stop and tell the owner.

## Plans

- Index: `docs/plans/README.md`. One plan per milestone or larger feature: `docs/plans/NNNN-short-name.md`.
- `/continue-plan` resumes from the active plan. Plan-mode drafts go to `docs/plans/drafts/` (ignored);
  an approved draft becomes a numbered plan.
- Tick a task and update "Next step" in the same commit as the work, only after its verification passed.
  If the approach changes, update the plan first and say why.

## Workflow

- One branch and PR per plan or logical change; Conventional Commits. Never commit to `main`.
- Ask before pushing, creating or changing the GitHub repository, or adding a large dependency.
- If midPoint behaves differently from its docs, trust what you observe and record it in `docs/midpoint-notes.md`.
- MCP tests use `quarkus-mcp-server-test` (`McpAssured`) and cover protocol versions 2025-11-25 and 2026-07-28.

## Done means

- `./mvnw verify` passes and `actionlint` is clean.
- New behaviour has tests; tools are tested through MCP, not only as Java methods.
- The plan is ticked with "Next step" updated; README and CHANGELOG describe user-visible changes.
- No security rule above is weakened.
