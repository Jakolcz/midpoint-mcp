# GitHub repository setup

Settings that can't live in files. Run these yourself with an authenticated `gh` (the commands work in PowerShell and
Bash). State checked on 2026-12-15: sections 0 to 5 are done, except that the ruleset lacks the "Helm chart" check
(section 1). Immutable releases (section 6) are off, and nothing has been released yet (section 7). CodeQL default setup
must stay off, because `codeql.yml` is the advanced setup.

## 0. Dependency graph (before any pull request)

The **Dependency review** check calls the dependency-graph API, which answers `403 Forbidden` while the graph is off,
so the check fails on every pull request. GitHub documents only the UI for this:
**Settings → Advanced Security → Dependency graph → Enable**.

Check: https://github.com/Jakolcz/midpoint-mcp/network/dependencies no longer says "Dependency graph is disabled", and
`gh api repos/Jakolcz/midpoint-mcp/dependency-graph/sbom` answers instead of `404`. Then re-run the failed check:
`gh run rerun <run-id> --failed`.

## 1. Protect `main` and require CI

Push the first PR and let CI run once, so the check names exist. Then create a ruleset from
[`github/ruleset-main.json`](github/ruleset-main.json): no deletion or force-push, changes only through pull requests,
and these checks must pass on an up-to-date branch: Build and test, Helm chart, Lint workflows, Dependency review,
Analyze (java-kotlin), Analyze (actions). `integration_id` 15368 is the GitHub Actions app, so only Actions can satisfy them.
"Build release", "Chart on kind" and the nightly midPoint tests run only when certain files change, so they can't be
required: a pull request that doesn't trigger them would wait for them forever. Look at them before merging.

```shell
gh api -X POST repos/Jakolcz/midpoint-mcp/rulesets --input docs/github/ruleset-main.json
```

Check: `gh api repos/Jakolcz/midpoint-mcp/rulesets` lists `main`.

When the file changes, or a job is renamed, update the existing ruleset with its ID from that list. Do it only after the
change to the workflow is merged; other open pull requests then need an update from `main` to get the new check.

```shell
gh api -X PUT repos/Jakolcz/midpoint-mcp/rulesets/29174514 --input docs/github/ruleset-main.json
```

## 2. Dependabot alerts and security updates

```shell
gh api -X PUT repos/Jakolcz/midpoint-mcp/vulnerability-alerts
gh api -X PUT repos/Jakolcz/midpoint-mcp/automated-security-fixes
```

Check: `gh api repos/Jakolcz/midpoint-mcp/automated-security-fixes` returns `"enabled":true`.

## 3. Secret scanning and push protection

Already on. To turn them on again if needed:

```shell
gh api -X PATCH repos/Jakolcz/midpoint-mcp -f "security_and_analysis[secret_scanning][status]=enabled" -f "security_and_analysis[secret_scanning_push_protection][status]=enabled"
```

Check: `gh api repos/Jakolcz/midpoint-mcp --jq .security_and_analysis`.

## 4. Private vulnerability reporting

`SECURITY.md` asks reporters to use it.

```shell
gh api -X PUT repos/Jakolcz/midpoint-mcp/private-vulnerability-reporting
```

Check: `gh api repos/Jakolcz/midpoint-mcp/private-vulnerability-reporting` returns `{"enabled":true}`.

## 5. Dependabot configuration

After the first push to `main`, open **Insights → Dependency graph → Dependabot** and confirm that
`.github/dependabot.yml` shows no errors for the `maven`, `docker` and `github-actions` entries.

## 6. Immutable releases (before the first release)

A published release's tag and files can then never change, and GitHub signs an attestation for the release that
`gh release verify` checks. It applies only to releases published after it is turned on.

```shell
gh api -X PUT repos/Jakolcz/midpoint-mcp/immutable-releases
```

Check: `gh api repos/Jakolcz/midpoint-mcp/immutable-releases` returns `"enabled":true`.

## 7. Public packages (once, after the first release)

The release workflow creates two packages on ghcr.io, the image `midpoint-mcp` and the chart `charts/midpoint-mcp`.
GitHub makes new packages private, even from a public repository, and only the web UI can change that. For each one, open
https://github.com/Jakolcz?tab=packages, then the package, **Package settings → Danger Zone → Change visibility →
Public**. A public package can't be made private again.

Don't push to these names by hand before the first release: a package that isn't linked to this repository refuses the
workflow's token.

Check, without being logged in:

```shell
docker logout ghcr.io
docker buildx imagetools inspect ghcr.io/jakolcz/midpoint-mcp:0.1.0
helm show chart oci://ghcr.io/jakolcz/charts/midpoint-mcp --version 0.1.0
```
