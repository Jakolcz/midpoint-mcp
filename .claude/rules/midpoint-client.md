---
paths:
  - "midpoint-client/**"
---

# midPoint REST client

- Plain Java (`java.net.http.HttpClient` + Jackson). No Quarkus, CDI or MicroProfile dependencies (ADR 0002).
- Read operations only. Read shadows with the `noFetch` option: fetching contacts the target system and can trigger
  consistency repairs. A method that fetches must say why in its Javadoc.
- Build queries through the escaping query builder. Never concatenate caller input into a query string.
- Map responses to our own records with only the fields we need. Drop passwords, encrypted values (`ProtectedStringType`),
  security answers and connector configuration secrets before anything leaves the module.
- TLS verification stays on. Support a custom CA through configuration; never add a trust-all option.
- Never log tokens, passwords, `Authorization` headers or response bodies.
- Support midPoint 4.8 LTS, 4.10 and 4.11. When a version behaves differently from its docs, record what you observed in `docs/`.
- Tests run against a mocked API on every PR; real midPoint containers run nightly.
