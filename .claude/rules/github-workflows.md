---
paths:
  - ".github/**"
---

# GitHub workflows and Dependabot

- Top-level `permissions: {}` or `contents: read`; grant more per job only where needed.
- Pin every action to a full commit SHA with the version in a comment: `uses: actions/checkout@<sha> # v6.0.1`.
  Look the SHA up with `gh api repos/<owner>/<repo>/git/ref/tags/<tag>` (dereference annotated tags).
- Never use `pull_request_target`. Pull request builds get no secrets; Dependabot PRs don't get them either.
- Every job has `timeout-minutes`; workflows set `concurrency` with `cancel-in-progress: true`.
- Run `actionlint` after every change; CI runs it too.
- Don't add a workflow that has nothing to run yet.
- Dependabot: weekly; Quarkus/Quarkiverse, test libraries and Actions are grouped; major updates stay outside groups.
