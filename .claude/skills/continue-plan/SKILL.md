---
name: continue-plan
description: Report where the project stands from docs/plans and recent commits, then continue with the active plan's next step.
argument-hint: "[plan number, e.g. 0002]"
disable-model-invocation: true
---

Resume work from the repository's plans. If an argument is given ($ARGUMENTS), use that plan; otherwise use the plan
marked "in progress" in `docs/plans/README.md`, else the one marked "approved". If there is none, say so and stop.

1. Read `docs/plans/README.md` and the chosen plan in full. Run `git status`, `git branch --show-current` and
   `git log --oneline -15`.
2. Report in at most five lines: plan and status, tasks done versus open, the "Next step", the branch, and anything
   blocked, skipped or failing according to the plan's progress log or the working tree.
3. Check that the code matches the ticked tasks and that the next step still makes sense. If not, update the plan first
   and say why before changing code.
4. Continue with the next step, following `CLAUDE.md`. Tick a task and update "Next step" in the same commit as the work,
   only after its verification passed, and add a dated line to the progress log.
5. Stop and ask before pushing, opening a PR, changing GitHub settings, adding a large dependency, or deciding anything
   the plan lists as open.
