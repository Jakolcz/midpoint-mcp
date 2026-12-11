# Contributing

Thanks for helping. Before larger changes, open an issue so we can agree on the approach.

- Build and test with `./mvnw verify` (JDK 25). Fix formatting with `./mvnw spotless:apply`.
- One branch and pull request per logical change. Commit messages follow
  [Conventional Commits](https://www.conventionalcommits.org/) (`feat:`, `fix:`, `docs:`, `ci:`, `build:`, `chore:`).
- Test new tools through MCP (`McpAssured`), for protocol versions 2025-11-25 and 2026-07-28.
- For changes that talk to midPoint, also run the real-midPoint tests: start and seed the development midPoint
  (`docker compose -f dev/compose.yaml up -d`, `dev/wait-for-midpoint.sh`, `dev/seed-failures.sh`, see the
  [README](README.md#development-midpoint)), then `./mvnw verify -Pmidpoint-it`. They run nightly against midPoint 4.8,
  4.10 and 4.11.
- Follow the security rules in the [README](README.md#security-model). A change that weakens one won't be merged.
- Larger features get a plan in [docs/plans](docs/plans/README.md); design decisions get an ADR in [docs/adr](docs/adr).
- Update `CHANGELOG.md` for user-visible changes.

By contributing you agree that your contribution is licensed under the Apache License 2.0.
