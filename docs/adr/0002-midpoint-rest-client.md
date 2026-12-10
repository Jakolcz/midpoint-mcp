# ADR 0002: Own thin client for the midPoint REST API

Status: accepted (2026-12-10)

## Context

`midpoint-client` must be plain Java. Evolveum publishes a Java client,
[midpoint-client-java](https://github.com/Evolveum/midpoint-client-java), checked on 2026-12-10:

- Maintained: 4.11.0 was tagged in October 2026, master is 4.12.0-SNAPSHOT.
- Its [documentation](https://docs.evolveum.com/midpoint/reference/master/interfaces/midpoint-client-java/) is marked
  "Partially implemented"; the 4.8 release notes list it as non-bundled with limited support.
- Published only to `nexus.evolveum.com`, not Maven Central.
- Pulls in Apache CXF and JAXB.
- Documents get, search, a few POST actions and modifications. No shadow operations.

We need a handful of read operations (`/self`, search, get with options such as `noFetch`, shadows, later audit records)
and tight control over which fields are kept, how errors are mapped and what is logged.

## Decision

Write our own client on `java.net.http.HttpClient` and Jackson (version managed by the Quarkus BOM, used without Quarkus).
Queries go through a builder that escapes values. Responses are mapped to our own records; raw midPoint JSON never leaves
the module.

## Consequences

- A few hundred lines to own and test, against a mocked API on every PR and real midPoint versions nightly (M1).
- No extra repository or CXF/JAXB on the classpath.
- Revisit if Evolveum's client reaches Maven Central and covers shadows.
