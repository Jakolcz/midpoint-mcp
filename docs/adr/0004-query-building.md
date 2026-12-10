# ADR 0004: midPoint Query Language through an escaping builder

Status: accepted (2026-12-10)

## Context

Security rule 5: tool arguments must never be concatenated into a midPoint query. midPoint's REST search accepts two
filter formats:

- **midPoint Query Language** (MQL) as text, e.g. `{"query": {"filter": {"text": "name contains \"ada\""}}}`.
  Evolveum's current format.
- **Structured XML/JSON filters** (`{"substring": {"path": ..., "value": ...}}`). Injection-safe by construction, but
  marked deprecated in 4.8 and 4.10 ("still supported and maintained, but it will no longer be extended"), and the REST
  docs show no substring example.

The MQL docs don't say how string values are escaped. Prism's sources do (checked 2026-12-10): the lexer
(`AxiomQueryLexer.g4`) reads a double-quoted string as `"` followed by `\"` or any character except newline and `"`, then
`"`; `AxiomStrings.fromDoubleQuoted` only turns `\"` into `"`. A backslash can't itself be escaped, so a value containing
`\` (for example one ending in `\`) has no unambiguous form, and newlines have none at all.

## Decision

- Queries are MQL text. `midpoint-client` composes each query itself; paths, operators and matching rules are constants
  there, and the client offers no API that takes filter text from callers.
- Every value goes through `Mql.quote`, which turns `"` into `\"`, wraps the value in double quotes, and rejects values
  containing a backslash or a control character with an error that doesn't repeat the value.
- `find_user` also rejects terms without a letter or digit, because the `polyStringNorm` matching rule drops
  punctuation and spaces and such a term would match every user.

## Consequences

- No user can be searched by a value containing a backslash; names with one are rare, and such users are still found
  by any other part of their name.
- `MqlTest` checks every quoted value against the lexer rule and midPoint's unescaping. `UserToolsMidpointIT` sends
  hostile terms such as `x" or name = "administrator` to midPoint 4.8, 4.10 and 4.11 every night; if a version ever
  stopped treating `\"` as a quote, the term would become a syntax error and the test would fail.
- If Evolveum drops MQL from REST or changes its string rules, revisit; the structured format is the fallback.
- Observed matching behaviour per version is in [docs/midpoint-notes.md](../midpoint-notes.md).
