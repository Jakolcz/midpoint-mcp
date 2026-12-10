# Project brief: MCP server for midPoint

You're starting a new repository with me. This file is the brief. In this session, set up the repository (milestone M0 below), then stop so I can review it. Later milestones get their own sessions.

I'm a senior Java developer. I know midPoint, ConnId, Keycloak, Quarkus and Kubernetes well, so skip the basics there. I'm new to MCP, so explain MCP-specific choices in a sentence or two when you make them.

## What we're building

An MCP server that lets AI assistants (Claude and others) answer questions about a company's midPoint, starting with: **"Why did provisioning fail for this user?"** Companies run it themselves, next to their own midPoint. The first version only reads data.

It must work in two ways from one codebase:

- **Local:** the assistant starts it on the user's machine over stdio, with the user's own midPoint credentials.
- **Remote:** a company hosts it over HTTP for many users, who log in through the company's OIDC provider.

A free competitor exists: https://github.com/Strazahq/midpoint-mcp-server (Go, Apache-2.0). Its strength is breadth. Ours is diagnosing provisioning problems well. You can read it for comparison, but don't copy its code.

## Decisions

| Topic | Decision |
|---|---|
| Name | `midpoint-mcp` (working name) **[confirm]** |
| GitHub owner / Maven group | `Jakolcz` / `dev.kolacek.midpoint` **[confirm]** |
| Visibility and license | Private repo, no license chosen yet **[confirm]** |
| Language and framework | Java 25, Quarkus, Quarkus MCP Server extension |
| Build | Maven with the wrapper, multi-module |
| midPoint versions | 4.8 LTS and 4.10. Check whether 4.11 is released, and if so propose adding it |
| MCP protocol | Serve both older clients (2025-11-25) and current ones (2026-07-28) |

Ask me about the **[confirm]** rows in one go at the start. Treat the rest as settled, but tell me if you find evidence that one of them is wrong.

## Architecture

Three Maven modules:

- `midpoint-client`: plain Java client for the midPoint REST API. No Quarkus dependency, so we could change framework cheaply. Before writing it, check whether Evolveum's own Java client covers our needs and record the outcome as an ADR.
- `diagnostics`: plain Java logic that gathers evidence about a provisioning failure and classifies the cause. Depends on `midpoint-client`.
- `server`: the Quarkus app. Defines the MCP tools, both transports, login and configuration. Keep it thin.

The server never calls an AI model. It returns structured evidence and the assistant does the reasoning. Classification is deterministic, and "unknown" is a valid result. It must never present a guess as a cause.

## Security rules

Companies will connect this to the system that controls their access rights, so these apply to every milestone:

1. **Read-only.** No tool creates, changes or deletes anything. A plain read can still have side effects in midPoint: fetching a shadow can contact the target system and trigger consistency repairs. Use `noFetch` for shadows unless a tool documents why it doesn't.
2. **Users act as themselves.** In remote mode, validate the user's token, including its audience, and exchange it for one that midPoint accepts. Never forward the incoming token and never fall back to an admin account. A service account with impersonation (`Switch-To-Principal`) is allowed only as an explicit opt-in for companies whose midPoint REST has no OIDC.
3. **Return chosen fields only.** Every tool returns a dedicated record type, never raw midPoint JSON. Passwords, encrypted values, security answers and connector configuration secrets never leave the server.
4. **Treat midPoint text as untrusted.** Names, descriptions and error messages may contain instructions aimed at the assistant. Return them as clearly marked data, with length limits. Paginate lists.
5. **No query injection.** Build midPoint queries through a builder that escapes values. Never concatenate tool arguments into a query.
6. **Careful logging.** Log one line per tool call with the user, tool, target OID and outcome. Never log tokens, passwords or response bodies. In stdio mode nothing but MCP messages may reach stdout.
7. **TLS verification stays on.** Support a custom CA through configuration.

## M0: repository setup (this session)

### 1. Check and plan

- Check that git, JDK 25, Docker and `gh` are available and tell me what's missing. Don't install anything without asking.
- Run `git init`, move this file to `docs/brief.md`, and create the plan structure described in step 2.
- Look up current versions in official documentation instead of relying on memory. As of December 2026 the docs showed Quarkus 4.0.x and Quarkus MCP Server 2.1.0.
- Write `docs/plans/0001-foundation.md`, show me a summary, and wait for my approval before continuing.

### 2. Plans and progress tracking

Plans live in the repo, and a new session must be able to continue from them with no other context.

- `docs/plans/README.md`: a table of all plans with status and a one-line summary. List M1 to M4 as upcoming, but don't write their plans yet.
- `docs/plans/NNNN-short-name.md`: one file per milestone or larger feature. Small fixes don't need one.
- `docs/plans/drafts/`: where plan mode saves its drafts, set with `"plansDirectory": "./docs/plans/drafts"` in `.claude/settings.json`. Ignore it in git. Once I approve a draft, turn it into a numbered plan.

Template:

```markdown
# 0001: Foundation

Status: in progress   (draft | approved | in progress | done | abandoned)
Next step: the single next thing to do

## Goal
## Out of scope
## Tasks
- [x] Maven modules build
- [ ] CI runs on pull requests
## Verification
Commands to run and the expected result.
## Decisions and open questions
## Progress log
- 2026-12-09: what changed, what was learned, what is blocked
```

How to use them:

- Tick tasks and update "Next step" in the same commit as the work.
- Tick a task only after its verification passed. If something is skipped or failing, say so in the plan.
- If the approach changes, update the plan first and tell me why.

Add a project skill `.claude/skills/continue-plan/SKILL.md`, so that `/continue-plan` reads the plan index, the active plan and recent commits, reports where we are in a few lines, and continues with the next step.

### 3. Claude Code configuration

- **`CLAUDE.md`**: aim for under 100 lines. Include what the project is, the build and test commands, the module map, the security rules in short form, the plan workflow, and what "done" means. Leave out anything obvious from the code. Run every command before you list it.
- **`.claude/rules/`**: topic rules with `paths` frontmatter, so they load only when relevant. Start with MCP tools (`server/**`), the midPoint client (`midpoint-client/**`) and GitHub workflows (`.github/**`).
- **`.claude/settings.json`**: allow Maven wrapper and read-only git commands, ask before `git push` and `gh`, and deny reading credential files such as `.env`.
- Ignore `CLAUDE.local.md` and `.claude/settings.local.json` in git.

### 4. Code skeleton

- The three modules build with `./mvnw verify`. The server starts and has one trivial `ping` tool with a test that calls it through MCP.
- Formatting is enforced with Spotless, and tests use JUnit.
- Decide whether stdio and HTTP fit in one application or need two thin ones. Check the extension's documentation and record the choice as an ADR.
- Short ADRs in `docs/adr/` for the main choices: Quarkus, REST client, transports.

### 5. GitHub Actions

- **`ci.yml`** on pull requests and pushes to main: build, formatting check and tests. Use Maven caching, a timeout, and cancel outdated runs.
- **Workflow linting** with actionlint, as part of CI.
- **Dependency review and CodeQL** if the repo is public. They may need a paid plan on private repos, so check, and if we can't use them, note it in the plan and leave them out.
- **All workflows:** minimal `permissions`, actions pinned to a full commit SHA with the version in a comment, no `pull_request_target`, and no secrets in pull request builds (Dependabot's pull requests don't get them).
- Don't add workflows that have nothing to run yet. Integration tests come in M1 and releases in M4.

### 6. Dependabot

`.github/dependabot.yml`, weekly, for Maven and GitHub Actions. Add Docker when the first Dockerfile exists.

- Group Quarkus and Quarkiverse updates, test libraries, and GitHub Actions, so I don't get a pull request per library.
- Keep major updates out of the groups.
- No auto-merge for now.

### 7. README and other files

- **`README.md`**: what it is, current status, how to build and run it, configuration, security model, supported midPoint versions, and a note that it isn't affiliated with Evolveum. Describe only what works today, and put plans under "Roadmap".
- **`SECURITY.md`**, a short **`CONTRIBUTING.md`**, **`CHANGELOG.md`**, a pull request template, `.gitignore`, `.gitattributes` and `.editorconfig`.
- **`LICENSE`** only once I've chosen one.
- **`docs/github-setup.md`**: repository settings that can't be stored as files, with the `gh` commands for them. Cover branch protection that requires CI, Dependabot alerts and security updates, secret scanning and private vulnerability reporting. I'll run these myself.

Skip CODEOWNERS, a code of conduct and issue forms for now.

### M0 is done when

- [ ] A fresh clone builds with `./mvnw verify`
- [ ] I can connect Claude Code to the local server and call `ping`, following only the README
- [ ] Workflows pass actionlint and `dependabot.yml` is valid
- [ ] `CLAUDE.md` is under 100 lines and every command in it works
- [ ] Plan 0001 is up to date and its "Next step" points to M1

When you get there, stop and give me a short summary: what works, what you couldn't verify, and what you need from me. CI can only be confirmed after the first push, so don't report it as passing before then.

## Later milestones

- **M1: first real tools, local mode.** `whoami` and `find_user` against a real midPoint, plus a Docker Compose file for a development midPoint. Tests use a mocked API on every pull request. Real midPoint containers start slowly, so run those nightly, for each supported version.
- **M2: provisioning diagnosis.** Show a user's access and accounts, list recent provisioning errors, and explain a specific failure. Seed a test midPoint with realistic failures: target system down, wrong credentials, duplicate account, broken mapping. Add a test proving that a seeded secret never appears in any tool's output.
- **M3: remote mode.** HTTP with OIDC login and token exchange, tested with Keycloak, including two users who see different data. Test with both MCP protocol versions.
- **M4: distribution.** Container image, Helm chart, simple local install, a release workflow with SBOM and provenance, and an admin guide. Claude's remote connectors need a publicly reachable HTTPS server, so the guide must cover companies that can't allow that.

## How we work

- One branch and pull request per plan or logical change, with Conventional Commits. Never commit directly to main after the initial commit.
- Ask before pushing, creating the GitHub repository, changing its settings, or adding a large dependency.
- Don't weaken a test or a security rule to make something pass. Tell me instead.
- If midPoint behaves differently from its documentation, trust what you observe and record it in `docs/`.

## Reference documentation

- Quarkus MCP Server: https://docs.quarkiverse.io/quarkus-mcp-server/dev/
- Quarkus MCP Server and OIDC: https://docs.quarkiverse.io/quarkus-mcp-server/dev/guides-oidc.html
- MCP specification: https://modelcontextprotocol.io/specification/2026-07-28/
- midPoint REST API: https://docs.evolveum.com/midpoint/reference/support-4.10/interfaces/rest/operations/
- midPoint REST authentication: https://docs.evolveum.com/midpoint/reference/master/interfaces/rest/concepts/authentication/
- midPoint OIDC: https://docs.evolveum.com/midpoint/reference/master/security/authentication/flexible-authentication/modules/oidc
- midPoint containers: https://docs.evolveum.com/midpoint/install/containers
- Claude Code instructions and rules: https://code.claude.com/docs/en/memory
- Dependabot options: https://docs.github.com/en/code-security/reference/supply-chain-security/dependabot-options-reference
