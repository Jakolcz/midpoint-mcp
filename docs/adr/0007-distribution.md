# ADR 0007: Releases are a zip, an image and a Helm chart from one tested build

Status: accepted (2026-12-15)

## Context

Until now, users had to build the server from source. Companies connect it to the system that controls their access
rights, so they need to know what they run and where it came from. Plan 0005 left five choices to the owner: how the
image is built (D1), its base (D2), how local users install (D3), how far CI tests the chart (D4) and how many
replicas remote mode supports (D5).

What we observed (plan 0005):

- The server needs to write only to `/tmp`.
- With the identity provider unreachable at startup, remote mode starts anyway. `/mcp` then answers 500 and the metadata
  endpoint 404, until the identity provider is back and a request reaches `/mcp`.
- `gh release create` with files attached creates a draft, uploads them and then publishes, which is the order that
  GitHub's immutable releases need.

## Decision

- **One build.** `release.yml` runs for a tag `vX.Y.Z` that matches the Maven version. The zip is the `quarkus-app/`
  directory that `./mvnw verify` just tested, and the image is made from that zip. Nothing is built twice.
- **Image (D1, D2).** A Dockerfile with only `COPY` steps, built with buildx for amd64 and arm64 on
  `gcr.io/distroless/java25-debian13:nonroot`: no shell, no package manager, not root. The digest is pinned, and
  Dependabot updates it. The image starts in local mode, like the zip; `QUARKUS_PROFILE=remote` switches it.
- **Local install (D3).** The zip (needs Java 25) or the image over stdio.
- **Chart (D4).** Hand-written, for remote mode only. It meets the `restricted` pod security standard and takes the
  client secret only from an existing Secret. Liveness and readiness are TCP checks: a readiness probe on the metadata
  endpoint would never succeed again after a late identity provider, because an unready pod gets no requests. Every
  pull request validates the rendered chart; a nightly job installs it into kind.
- **One replica (D5).** Sessions of protocol version 2025-11-25 live in one pod's memory, and so do their owners
  (ADR 0006).
- **Provenance and SBOM.** GitHub artifact attestations for the zip, the image and the chart, signed through Sigstore,
  so there is no key to keep. `quarkus-cyclonedx` writes the server's SBOM, which is attested for the zip and the
  image. BuildKit adds an SBOM of the whole image.
- **Least privilege.** Only the publish job can write, and it runs no Maven. Pull requests run the build job alone.

## Alternatives

- **Quarkus' Jib extension** (D1, option B). No Dockerfile, but the base image would be a property that Dependabot
  doesn't update.
- **Temurin or UBI as the base** (D2, options B and C). Both have a shell and more packages to patch. The distroless
  image has the same Temurin build of Java.
- **An uber-jar instead of the zip.** One file, but a second build that the tests don't run.
- **An MCP Bundle for Claude Desktop, or native executables** (D3, options B and C). Both need a build and code signing
  per operating system. Left for a later plan if someone asks.
- **A health extension for the probes.** It would report nothing more: readiness must not depend on midPoint, and
  nothing else can fail on its own.
- **Signing with cosign and our own key.** A key to protect and publish, for what attestations already prove.

## Consequences

- Once immutable releases are on, a published version can't be repaired, only followed by the next one.
- `docs/releasing.md` is the release procedure; the owner pushes the tag.
- Debugging a pod needs `kubectl debug`, because the image has no shell.
- Tool calls through the chart and the arm64 image are not tested automatically.
- The signing, the push to ghcr.io and the GitHub release can't be rehearsed on a pull request.
