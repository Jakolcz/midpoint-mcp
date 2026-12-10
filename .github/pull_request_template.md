## What and why

<!-- What changes, and why. Link the plan (docs/plans/NNNN-...) if there is one. -->

## Checks

- [ ] `./mvnw verify` passes
- [ ] New or changed tools are tested through MCP for protocol versions 2025-11-25 and 2026-07-28
- [ ] The plan's tasks and "Next step" are updated (if this belongs to a plan)
- [ ] README and CHANGELOG describe user-visible changes

## Security

- [ ] Nothing creates, changes or deletes data in midPoint or a target system
- [ ] Tool output uses dedicated records; no secrets, tokens or raw midPoint JSON
- [ ] midPoint text is returned as marked, length-limited data
- [ ] Logs contain no tokens, passwords or bodies
