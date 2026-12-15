---
paths:
  - ".github/**"
---

# GitHub workflows and Dependabot

- Top-level `permissions: {}` or `contents: read`; grant more per job only where needed.
- Pin every action to a full commit SHA with the version in a comment: `uses: actions/checkout@<sha> # v6.0.1`.
  Look the SHA up with `gh api repos/<owner>/<repo>/git/ref/tags/<tag>` (dereference annotated tags).
- Never use `pull_request_target`. Pull request builds get no secrets; Dependabot PRs don't get them either.
- Every job has `timeout-minutes`; workflows set `concurrency` with `cancel-in-progress: true`, except for a release
  in progress.
- Only `release.yml`'s publish job may write contents, packages or attestations. It runs for tags only, runs no Maven and
  uses no actions but GitHub's own and `azure/setup-helm`. Its build job is the pull requests' dry run and stays
  read-only.
- Put a command's output into a variable before writing it to `$GITHUB_OUTPUT`: `echo "x=$(cmd)"` hides its failure.
- Run `actionlint` after every change; CI runs it too.
- Don't add a workflow that has nothing to run yet.
- Dependabot: weekly; Quarkus/Quarkiverse, test libraries and Actions are grouped; major updates stay outside groups.
