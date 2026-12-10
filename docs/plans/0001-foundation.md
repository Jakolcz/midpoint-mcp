# 0001: Foundation

Status: done
Next step: none. M1 continues in plan 0002 (first real tools, local mode).

## Goal

Milestone M0 from [docs/brief.md](../brief.md): a repository where a fresh clone builds with `./mvnw verify`,
the server starts and exposes one `ping` tool over stdio (local mode) and Streamable HTTP (remote mode),
CI checks every pull request, and a new Claude Code session can continue from the plans alone.

## Out of scope

- Any midPoint call, `whoami`, `find_user`, Docker Compose, integration-test workflow (M1).
- Diagnostics logic (M2). OIDC, token exchange, Keycloak (M3). Dockerfile, image, Helm, releases (M4).
- Per-tool-call audit logging (security rule 6): starts in M1 with the first tool that has a user and a target OID.
  `ping` has neither. M0 only makes sure stdout carries nothing but MCP messages and request bodies aren't logged.
- CODEOWNERS, code of conduct, issue forms.

## Versions (looked up 2026-12-10)

| Component | Version | Source |
|---|---|---|
| JDK | 25 (Temurin 25.0.0 locally) | Quarkus 4.0: Java 21 minimum, 25 recommended |
| Quarkus platform | 4.0.2 | Maven Central `io.quarkus.platform:quarkus-bom`, 2026-12-09 |
| Quarkus MCP Server | 3.0.0.Alpha1 (see D1) | pinned by `io.quarkus.platform:quarkus-mcp-server-bom:4.0.2` |
| Maven (wrapper) | 3.9.16, wrapper 3.3.4, `only-script` with SHA-256 check | what `quarkus-maven-plugin:4.0.2:create` generates; Quarkus 4.0 guides name 3.9.16 |
| Spotless Maven plugin | 3.12.0 with palantir-java-format 2.103.0 | Maven Central |
| JUnit | via Quarkus BOM, artifact `io.quarkus:quarkus-junit` (renamed from `quarkus-junit5` in 4.0) | Quarkus 4.0 testing guide |
| midPoint | 4.8 LTS (4.8.15), 4.10, 4.11 (see D2) | docs.evolveum.com/midpoint/release |

## Decisions and open questions

Confirmed by the owner on 2026-12-10:

- Name `midpoint-mcp`, GitHub `Jakolcz/midpoint-mcp`, Maven groupId `dev.kolacek.midpoint.mcp`.
  Modules and artifactIds `midpoint-client`, `diagnostics`, `server`; Java packages `dev.kolacek.midpoint.mcp.{client,diagnostics,server}`.
- The repository is public under Apache-2.0 (it already was: the initial commit on GitHub holds the LICENSE).
  So CodeQL and dependency review are free and go into CI.
- actionlint may be installed locally.

Approved by the owner on 2026-12-10 with option A for D1 (evidence contradicts or extends the brief):

- **D1. Quarkus 4.0.x and MCP Server 2.1.0 don't go together.** The extension's README maps 2.1.x to Quarkus 3.x (3.40+)
  and 3.0.x to Quarkus 4.x; 2.1.0 is built against Quarkus 3.40.1.2; the Quarkus 4.0.2 platform pins 3.0.0.Alpha1.
  - **A (recommended): Quarkus 4.0.2 + MCP Server 3.0.0.Alpha1**, through the platform BOM. 3.0.0.Alpha1's release
    notes are the Quarkus 4 move only, so MCP features match 2.1.0 (2026-07-28 support, configurable protocol versions).
    No Quarkus 3→4 migration later: Jackson 3, Vert.x 5 and removed OIDC config would otherwise hit M3 directly.
    Risk: alpha API changes, and 4.0 is not LTS (first 4.x LTS is 4.2, planned end of March 2027).
    Move to 3.0.x final and Quarkus 4.2 LTS when they ship.
  - B: Quarkus 3.40.2 LTS (supported to September 2027) + MCP Server 2.1.0. Both stable, but a framework-major migration before or after M4.
- **D2. midPoint 4.11 is released** (2026-10-21, feature release, supported to 2028-10-20; 4.11.1 exists).
  Propose supporting 4.8 LTS, 4.10 and 4.11. Note that 4.10 support ends 2027-11-26 and 4.12 LTS is planned for October 2027.
- **D3. Both MCP protocol versions from one server.** 2025-11-25 is stateful (`initialize` handshake, sessions);
  2026-07-28 is stateless (version and capabilities in every request, no handshake) and explicitly allows a server
  to serve both eras. The extension implements 2026-07-28, calls 2025-11-25 and earlier "stateful mode", and enables all
  implemented versions by default (`quarkus.mcp.server.supported-protocol-versions`). M0 proves it with a `ping` test per
  version. If the extension can't serve 2025-11-25, I report it instead of dropping the requirement.
  Note: 2026-07-28 removed the protocol-level `ping` method; our `ping` is a tool (`tools/call`), which is unaffected.

Decided here, recorded as ADRs during M0:

- **ADR 0001 Quarkus**: as in the brief, versions per D1.
- **ADR 0002 midPoint REST client: write our own thin client** on `java.net.http.HttpClient` + Jackson (version from the
  Quarkus BOM, used without Quarkus). Evolveum's `midpoint-client-java` is maintained (4.11.0 released October 2026), but its
  docs page says "Partially implemented", the 4.8 release notes call non-bundled items' support limited, it is published only
  to nexus.evolveum.com (not Maven Central), it pulls Apache CXF and JAXB, and documents no shadow operations.
  We need few endpoints (`/self`, search, get with options such as `noFetch`, shadows, later audit) and full control over
  which fields are kept and what is logged. M0 creates the empty module only; the client itself comes in M1.
- **ADR 0003 Transports: one application.** Verified in the 3.0.0.Alpha1 sources: `quarkus.mcp.server.stdio.enabled` is
  runtime config, `quarkus.mcp.server.http.enabled` is build-time. So the HTTP transport is always built in, and local mode
  (the default config) turns off the network listener with the runtime `quarkus.http.host-enabled=false`; remote mode is the
  `remote` profile (listener on, stdio off). Checked by hand: local mode opens no TCP port, writes 0 bytes to stdout outside
  MCP and exits on stdin EOF; remote mode answers `initialize` (2025-11-25) and stateless `tools/call` (2026-07-28) on
  `/mcp` and keeps running without stdin.
- Structured tool results are also sent as JSON text (`quarkus.mcp.server.tools.structured-content.compatibility-mode=true`):
  without it `content` is empty, which clients that only read text content would show as nothing.
- Remote mode in M0 has no authentication and listens on all interfaces; the README says not to expose it. The extension
  warns at startup that CORS must be enabled for Streamable HTTP; the spec requires `Origin` validation. Both belong to M3.
- Formatting: Spotless with palantir-java-format, `spotless:check` bound to `verify`.
- MCP tests: `quarkus-mcp-server-test` (McpAssured). Streamable HTTP in a `@QuarkusTest`; stdio against the packaged jar in
  a `@QuarkusIntegrationTest` (Failsafe), which also proves nothing but MCP messages reach stdout.
- CI: `ci.yml` (build, format check, tests via `./mvnw verify`; actionlint; dependency review on pull requests) and `codeql.yml`
  (Java, build mode none, weekly too). Actions pinned to commit SHAs. No Docker in Dependabot until a Dockerfile exists.
- Dependency review reads the GitHub dependency graph, which only parses `pom.xml` statically; versions coming from the
  imported Quarkus BOM may be missing. Acceptable for M0; revisit with a dependency-submission action if it misses real issues.

Open questions (not blocking M0):

- midPoint REST and OIDC: the 4.8 REST auth docs show only Basic, `Switch-To-Principal` (needs the
  `authorization-rest-3#proxy` authorization) and SecQ. The current docs describe a REST `resourceServer` (JWT or opaque
  token) without saying since which version. Check per version in M1 before designing M3.
- `noFetch` as a REST option (`?options=noFetch`) isn't shown in the REST docs; verify against a real midPoint in M1.
- Local environment: `java` on PATH is JDK 21, `JAVA_HOME` is JDK 25. The wrapper uses `JAVA_HOME`, but `java -jar` for local
  mode needs JDK 25, so the README says so. Docker is installed but the daemon wasn't running; M0 doesn't need it, M1 does.

## Tasks

- [x] Plan structure: `docs/brief.md`, `docs/plans/README.md`, this plan, `docs/plans/drafts/` ignored, `plansDirectory` set
- [x] Maven skeleton: parent POM, modules `midpoint-client`, `diagnostics`, `server`, wrapper, Java 25, Spotless
- [x] `ping` tool with MCP tests: HTTP with protocol 2025-11-25 and 2026-07-28, stdio against the packaged jar
- [x] Local and remote mode from one artifact: verify the transport switches at runtime and no TCP listener in local mode
- [x] ADRs 0001 Quarkus, 0002 midPoint REST client, 0003 transports
- [x] Claude Code config: `CLAUDE.md` (under 100 lines, every command run), `.claude/rules/` (server, midpoint-client, GitHub workflows), `.claude/settings.json` permissions, `/continue-plan` skill
- [x] GitHub Actions: `ci.yml`, `codeql.yml`; minimal permissions, SHA-pinned, no `pull_request_target`, no secrets
- [x] Dependabot: Maven and GitHub Actions weekly, grouped, majors outside groups. Validated by GitHub's own parser
  after the merge: the `maven` and `github_actions` update jobs both ran successfully (see progress log).
- [x] README, SECURITY.md, CONTRIBUTING.md, CHANGELOG.md, PR template, `.gitattributes`, `.editorconfig`
- [x] `docs/github-setup.md` with `gh` commands for branch protection, Dependabot alerts and security updates, secret scanning, private vulnerability reporting
- [x] Fresh-clone build, actionlint clean, this plan up to date with "Next step" pointing to M1
- [x] After the owner approves the push and opens the PR: CI passes on GitHub

## Verification

| Check | Command | Expected |
|---|---|---|
| Build, format, unit and MCP tests | `./mvnw verify` | `BUILD SUCCESS`; `ping` tests pass for both protocol versions and stdio |
| Fresh clone | `git clone <repo> <tmp> && cd <tmp> && ./mvnw verify` | `BUILD SUCCESS` with no local state |
| Local mode | `claude mcp add` command from the README, then ask Claude Code to call `ping` | tool answers |
| Remote mode | start with `-Dquarkus.profile=remote`, then call `ping` over `http://localhost:8080/mcp` | tool answers; local mode opens no port |
| Workflows | `actionlint` | no output, exit 0 |
| Dependabot config | validate against SchemaStore's `dependabot-2.0` schema; after push, the repo's Dependabot page shows no config error | valid |
| CLAUDE.md | `wc -l CLAUDE.md`, and run each command it lists | under 100 lines, all commands work |
| CI | first PR on GitHub | all jobs green (only confirmable after push) |

## Progress log

- 2026-12-10: Brief read. Repo already existed on GitHub (public, Apache-2.0 initial commit), so `git init` was not needed;
  work happens on branch `chore/0001-foundation`. Tools: git 2.49, JDK 25 via `JAVA_HOME` (PATH has 21), Maven 3.10.0, `gh` 2.96
  logged in, Docker 29.1 client without a running daemon, actionlint missing (owner approved installing it).
  Versions and compatibility researched; D1–D3 raised for approval.
- 2026-12-10: Plan approved with D1 option A (Quarkus 4.0.2 + MCP Server 3.0.0.Alpha1). Maven wrapper uses 3.9.16, as
  generated by Quarkus 4.0.2, instead of the 3.10.2 first listed.
- 2026-12-10: M0 implemented on `chore/0001-foundation`. `./mvnw verify` passes in a fresh clone of the branch (with a warm
  local Maven cache; CI will show a cold build). actionlint 1.7.12 reports nothing. `CLAUDE.md` is 67 lines and each command
  in it was run. Not verified yet: CI on GitHub (needs a push), `dependabot.yml` (needs the merge), and connecting Claude
  Code by following the README (the `claude` CLI isn't installed on this machine; the same `java -jar` command line answers
  `ping` over stdio). Observed: the extension logs a CORS warning at startup in both modes; in remote mode it listens on
  all interfaces and logs to stdout.
- 2026-12-10: Branch pushed, PR #1 opened. Build and test, Lint workflows and CodeQL pass; Dependency review fails with
  `403 Forbidden` from the dependency-graph compare API. Cause: the repository's dependency graph is disabled (its public
  dependency page says so; the owner's own token gets the same 403). The plan wrongly assumed it is on for public repos.
  Fix is a repository setting, so `docs/github-setup.md` now has it as step 0, before any PR. Blocked on the owner turning
  it on; the workflow itself is unchanged.
- 2026-12-10: Owner enabled the dependency graph; the compare API now answers. Re-ran Dependency review on 7809058: all six
  checks pass (Build and test, Lint workflows, Dependency review, Analyze (java-kotlin), Analyze (actions), CodeQL).
- 2026-12-10: PR #1 merged. Owner ran `docs/github-setup.md` steps 1–4; checked with read-only `gh api`: ruleset `main`
  active, Dependabot alerts and security updates on, secret scanning and push protection on, private vulnerability
  reporting on. Step 5: Dependabot's `maven` and `github_actions` jobs ran successfully; its PRs #2 (Surefire/Failsafe
  3.6.1) and #3 (wrapper Maven 3.10.2) passed CI and were merged, so the wrapper now uses Maven 3.10.2, not the 3.9.16 in
  the versions table. The push run of the PR #1 merge failed once because `wget` couldn't download Maven 3.9.16 from
  Maven Central; every later push to `main` passed, so it was transient. Still not verified by me: connecting Claude
  Code by following the README (no `claude` CLI on this machine). Docker's daemon now runs (server 29.1.3). Plan done.
