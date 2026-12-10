# GitHub repository setup

Settings that can't live in files. Run these yourself with an authenticated `gh` (the commands work in PowerShell and
Bash). State checked on 2026-12-10: secret scanning and push protection were already on; the dependency graph,
Dependabot alerts, Dependabot security updates, private vulnerability reporting and branch rules were off; CodeQL default
setup was off (it must stay off, because `codeql.yml` is the advanced setup).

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
and these checks must pass on an up-to-date branch: Build and test, Lint workflows, Dependency review,
Analyze (java-kotlin), Analyze (actions). `integration_id` 15368 is the GitHub Actions app, so only Actions can satisfy them.

```shell
gh api -X POST repos/Jakolcz/midpoint-mcp/rulesets --input docs/github/ruleset-main.json
```

Check: `gh api repos/Jakolcz/midpoint-mcp/rulesets` lists `main`. If a job is renamed in a workflow, update the ruleset.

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
`.github/dependabot.yml` shows no errors for the `maven` and `github-actions` entries.
