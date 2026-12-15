# 0005: Distribution

Status: done
Next step: none; 0.1.0 is released and no further milestone is planned.

## Goal

Milestone M4 from [docs/brief.md](../brief.md): companies and users can install released builds instead of building
from source. A tag produces a GitHub release with the server, a multi-architecture container image and a Helm chart,
each with an SBOM and build provenance that anyone can verify with `gh attestation verify`. Local mode installs in one
`claude mcp add` line, either from the release download (needs JDK 25) or from the image (needs Docker or Podman).
Remote mode installs with the Helm chart. An admin guide covers deployment, the identity provider and midPoint setup,
upgrades, troubleshooting, and companies that can't expose a public HTTPS server to Claude's connectors. The tools
and both modes behave as in M3.

## Out of scope

- Native executables, MCP Bundles (`.mcpb`) for Claude Desktop, JBang, Homebrew, winget or Scoop packages (see D3).
- Listing in the MCP registry (in preview, breaking changes and data resets possible) or in Claude's connector
  directory; Docker Hub, Artifact Hub, Maven Central.
- Several replicas behind a load balancer (see D5), metrics, an operator, OpenShift Routes, NetworkPolicies in the
  chart (the guide recommends one).
- TLS inside the pod: it still terminates at the ingress or proxy, as in M3.
- Image vulnerability scanning in CI. Dependabot keeps the pinned base image current; scanning can come later.
- Testing Claude's hosted connectors (claude.ai, Claude Desktop, mobile) against a deployment: it needs a public HTTPS
  server, which CI doesn't have. The guide describes it from Anthropic's documentation and marks it untested.
- Code signing with keys of our own or GPG-signed tags. Attestations are signed through Sigstore by GitHub.

## Evidence gathered (2026-12-14)

- **Quarkus 4.0** (guides for container images, CycloneDX, management interface and SmallRye Health; the 4.0.2 BOM):
  - Container image extensions: jib, docker, podman, buildpack, openshift. Jib needs no Docker daemon to push, builds
    several platforms with `quarkus.jib.platforms` (the base must be a multi-platform index), and for Java 25 defaults
    to `registry.access.redhat.com/ubi10/openjdk-25-runtime:1.24`. The docker extension uses
    `src/main/docker/Dockerfile.jvm` and buildx (`quarkus.docker.buildx.platform`). The guide mentions neither OCI
    labels nor image SBOMs.
  - `io.quarkus:quarkus-cyclonedx` (in the BOM) writes a CycloneDX SBOM of the application distribution on every
    build, as `target/quarkus-run-cyclonedx.json` (JSON by default; `runtime-only`, `embedded.enabled` and
    `endpoint.enabled` default to false). The `quarkus:dependency-sbom` goal records the full dependency graphs
    instead.
  - The management interface (`quarkus.management.enabled`, port 9000) takes health and metrics endpoints and has its
    own authentication, off by default. SmallRye Health serves `/q/health/live`, `/ready` and `/started`. Neither
    page says whether quarkus-oidc adds a readiness check, or what the server does when the identity provider is
    unreachable at startup.
- **Base images** (registry manifests read on 2026-12-14; nothing pulled):

  | Image | Platforms | User | JDK |
  |---|---|---|---|
  | `gcr.io/distroless/java25-debian13:nonroot` | amd64, arm64, s390x, ppc64le, riscv64 | 65532 | 25.0.5.1 |
  | `eclipse-temurin:25-jre-noble` | amd64, arm64, s390x, ppc64le, riscv64 | root | 25.0.5.1+2 |
  | `registry.access.redhat.com/ubi10/openjdk-25-runtime` | amd64, arm64, s390x, ppc64le | 185 | 25 (built 2026-12-08) |

  Distroless has no shell or package manager (`:debug-nonroot` adds busybox) and is signed with cosign. Temurin is
  Ubuntu 24.04 with a shell and apt. UBI 10 has microdnf and Red Hat's OpenJDK build.
- **GitHub artifact attestations** (docs and the `actions/attest*` READMEs):
  - `actions/attest@v4` is the action to use. `attest-build-provenance` v4 is a wrapper around it, and
    `attest-sbom` is being deprecated in its favour. Inputs: `subject-path`, or `subject-name` with `subject-digest`
    for an image, `push-to-registry`, and `sbom-path` (CycloneDX or SPDX JSON, at most 16 MB).
  - Permissions: `id-token: write`, `attestations: write`, `contents: read`, plus `packages: write` for registry
    images. Free for public repositories. GitHub claims no SLSA build level on these pages.
  - Users verify with `gh attestation verify <file> -R <owner>/<repo>` or
    `gh attestation verify oci://ghcr.io/<owner>/<image>:<tag> -R <owner>/<repo>`.
  - Immutable releases (a repository setting): after publishing, the tag and assets can't change and the tag name
    can't be reused. GitHub then creates a release attestation itself. The docs recommend creating the release as a
    draft, attaching the assets, then publishing. `gh release verify <tag>` and `gh release verify-asset <tag> <file>`
    check them.
- **Helm** (helm.sh and GitHub): Helm 4 is current (4.3.3, 2026-12-06). Helm 3 gets security fixes until February
  2027. Charts with `apiVersion: v2` work unchanged in Helm 4. `helm push <chart>.tgz oci://ghcr.io/<owner>/charts`
  publishes to an OCI registry. Since 4.3.3 / 3.22.2, `$ref` to an external location in `values.schema.json` fails.
  chart-testing (`ct lint`, `ct install`) has action v2.9.0. kubeconform validates rendered manifests with
  `-kubernetes-version`, `-strict` and `-summary` and reads from stdin.
- **Claude's connectors** (support.claude.com article 11175166, claude.com/docs/connectors, platform.claude.com IP
  addresses, code.claude.com MCP docs, the MCPB manifest spec 0.3):
  - A custom connector in claude.ai, Claude Desktop, Cowork or the mobile apps is called "from Anthropic's cloud
    infrastructure, rather than from your local device". The server must be reachable from the internet on port 443
    (no other port). Private networks and VPNs don't work unless the firewall allows Anthropic's outbound ranges
    `160.79.104.0/21` and `153.61.208.0/20`. All Anthropic customers share those ranges, so they must not be the only
    access control. The identity provider's metadata and token endpoints are called from the same ranges.
  - Sign-in: PKCE (S256) always, then CIMD or DCR by default, or "Your own OAuth client" with a client ID (and secret)
    registered at the identity provider with redirect URI `https://claude.ai/api/mcp/auth_callback`. A 401 with
    `resource_metadata` is required, the metadata's `resource` must equal the URL as entered, only the first
    authorization server is used, and Claude asks for `offline_access` when the provider lists it.
  - Team and Enterprise owners add a custom connector for the organisation; each user then signs in on their own.
  - Claude Desktop's local servers (`claude_desktop_config.json`) run on the user's machine and use its network.
    MCP Bundles support `node`, `python`, `binary` and `uv` servers; a Java server would have to ship as `binary` with
    its own Java runtime.
  - Claude Code: `claude mcp add --transport http <name> <url>`, sign-in through `/mcp` with a browser and a loopback
    callback (`--callback-port`, `--client-id`, `--client-secret` for a pre-registered client). The page doesn't say
    in so many words that Claude Code calls remote servers from the user's machine, but its wording about servers on
    the local network implies it. Not observed yet.
- **This repository**: the server is packaged as Quarkus' fast-jar (`server/target/quarkus-app/`), and `PingStdioIT`,
  `UserToolsStdioIT`, `RemoteStartupIT` and `RemoteModeMidpointIT` run exactly that layout. The project version is
  `0.1.0-SNAPSHOT`, the license Apache-2.0, the repository public. Dependabot covers Maven and Actions; the brief asks
  for Docker once a Dockerfile exists. Remote mode refuses an `OIDC_ISSUER_URL` over plain HTTP to another machine,
  and the dev Keycloak issues tokens for `http://localhost:8180` ([docs/midpoint-notes.md](../midpoint-notes.md)), so
  a pod in a cluster can't use the dev realm as it is.

## Decisions

Approved by the owner on 2026-12-14 with the recommended option for each of D1–D5.

- **D1. How the image is built.**
  - **A (recommended): a Dockerfile built with buildx.** It copies the tested `quarkus-app/` onto the base image, for
    linux/amd64 and linux/arm64. It has no `RUN` step, so building for arm64 needs no emulation. Dependabot's
    `docker` ecosystem keeps the base image's pinned digest current, and BuildKit can attach an image SBOM.
  - B: the Quarkus Jib extension. No Dockerfile and no daemon, and the layers are split automatically. But the base
    image is a property in `application.properties`, where Dependabot can't update it, and the image SBOM needs a
    separate scanner.
- **D2. Base image.**
  - **A (recommended): `gcr.io/distroless/java25-debian13:nonroot`.** No shell or package manager, so the fewest
    packages to patch and nothing for an attacker to use. It runs as 65532 without any setup and is signed with cosign.
    For debugging, `kubectl debug` or the `:debug-nonroot` variant.
  - B: `eclipse-temurin:25-jre-noble`. Familiar, with a shell, but it runs as root unless the Dockerfile sets a user,
    and Ubuntu's packages bring more scanner findings.
  - C: `ubi10/openjdk-25-runtime`, Quarkus' default. Red Hat's OpenJDK, UID 185, fits OpenShift shops. It has a shell
    and microdnf, and its tags don't name the JDK patch.
- **D3. Local install.**
  - **A (recommended): the release zip and the image.** The zip is the tested `quarkus-app/` directory
    (`java -jar midpoint-mcp-<version>/quarkus-run.jar`, needs JDK 25); the image runs stdio with
    `docker run -i --rm -e MIDPOINT_URL -e MIDPOINT_USERNAME -e MIDPOINT_PASSWORD ghcr.io/jakolcz/midpoint-mcp:<version>`.
    The README gives the `claude mcp add` line for each, and the release workflow smoke-tests both.
  - B: A plus an MCP Bundle for Claude Desktop. One click to install, and the password is kept in the OS keychain.
    But the bundle needs its own Java runtime for each platform (Windows x64, macOS arm64 and x64, Linux), built on
    each runner OS, and unsigned executables run into Gatekeeper and SmartScreen. It could be its own plan.
  - C: native executables (GraalVM / Mandrel). No Java needed, but a build per OS, native-image configuration for
    Jackson and OIDC, slow builds, and the same signing problem.
- **D4. How far CI tests the Helm chart.**
  - **A (recommended): static checks on every pull request, plus an install into kind.** Every pull request runs
    `helm lint` and pipes `helm template` (default values and a full example) into `kubeconform -strict` for
    the oldest and newest Kubernetes versions still supported upstream. The nightly, and pull requests that change
    the chart or the Dockerfile, also install the chart into kind with the image just built, and wait until the pod
    is ready under the restricted pod security standard. That proves the security context (read-only root
    filesystem, non-root) and the probes work. Tool calls through the chart are not tested: they would need an
    identity provider with TLS inside the cluster (see Evidence).
  - B: static checks only. Cheap, but a chart that renders can still fail to start (writable paths, user, probes).
  - C: end to end in kind: Keycloak with TLS, midPoint and the chart, two users calling tools. It is the strongest
    test, but it brings a second dev stack to maintain.
- **D5. Replicas and MCP sessions.**
  - **A (recommended): one replica by default, and the documentation says why.** A 2025-11-25 session and its owner
    (`SessionOwners`) live in the memory of one pod. With several replicas, a 2025-11-25 client needs session
    affinity on the `Mcp-Session-Id` header; 2026-07-28 is stateless. The guide explains this and marks several
    replicas as untested. A restarted pod ends open 2025-11-25 sessions, and clients start new ones.
  - B: support several replicas now: affinity settings in the chart, and two replicas in the kind test (with D4 C,
    since it needs tool calls).

## Decided here (no owner decision needed)

- **What is released**, from one workflow and one build. Everything is published from a pushed tag `vX.Y.Z`, never
  from a branch:
  - `midpoint-mcp-<version>.zip`: the `quarkus-app/` directory that `./mvnw verify` built and tested, plus `LICENSE`.
    An uber-jar would be a second, untested build.
  - its CycloneDX SBOM;
  - the image `ghcr.io/jakolcz/midpoint-mcp:<version>` for amd64 and arm64;
  - the chart `oci://ghcr.io/jakolcz/charts/midpoint-mcp`, whose version is the app version.
- **Versions**: the release commit sets the Maven version to `X.Y.Z` and moves the CHANGELOG's Unreleased section
  under it. The workflow refuses a tag that doesn't match the Maven version. The next commit sets `X.Y+1.0-SNAPSHOT`.
  `docs/releasing.md` lists the steps. Pushing the tag is the owner's step.
- **SBOM and provenance**: `quarkus-cyclonedx` produces the app SBOM (`runtime-only`, so without build-only
  libraries; its endpoint stays off). BuildKit adds the image SBOM, which covers the OS packages and the JDK too. `actions/attest@v4` attests build
  provenance for the zip, the image and the chart (the latter two also in the registry) and the app SBOM for the zip
  and the image. The image SBOM is part of the pushed image, so its provenance covers it. The release is created as a draft, gets its assets, and is published last, so with immutable releases on,
  GitHub adds a release attestation. The README shows the `gh attestation verify` and `gh release verify` commands.
  It claims no SLSA level.
- **Workflow shape**: `release.yml` runs on `v*` tags. On pull requests that change it, the Dockerfile, the chart
  or the root POM (so also the release commit), it runs as a dry run that builds everything and pushes nothing. The build job has `contents: read`; only the
  publish job, which runs for tags only, gets `contents: write`, `packages: write`, `id-token: write` and
  `attestations: write`. Before the release is published, the zip and the pushed image run the stdio smoke test.
  Actions are pinned by SHA as everywhere.
- **Image**: the default command is local mode (stdio), as with the jar; remote mode is `QUARKUS_PROFILE=remote`,
  which the chart sets. The image declares no shell entrypoint, has OCI labels (`source` and `licenses` in the
  Dockerfile; the release workflow adds `version` and `revision`), and sets the JVM to use a share of the container's memory. A small script `dev/smoke-stdio.sh <command…>`
  sends `initialize` and calls `ping` over stdio, and fails on any line on stdout that is not an MCP message. CI and
  the release workflow run it against the zip and the image.
- **Chart** (`charts/midpoint-mcp`, hand-written; the generated quarkus-helm charts are harder to review):
  - Values: the settings from the README's configuration table. The client secret comes from an existing Secret only
    (`oidc.existingSecret`), never from a value. midPoint's CA comes from a ConfigMap mounted for `MIDPOINT_CA_FILE`.
  - Optional Ingress that routes only `/mcp` and the metadata path, for the host in `mcpPublicUrl`, whose path must
    then be `/mcp`. `replicaCount: 1`.
  - Pod and container security context meet the `restricted` pod security standard: non-root, read-only root
    filesystem with an `emptyDir` at `/tmp`, the only place the server writes (task 1), no privilege escalation, all
    capabilities dropped, `RuntimeDefault` seccomp.
  - Probes: no health extension. It would report nothing more, since readiness must not depend on midPoint, and it
    can come later with metrics on the management port. Liveness and readiness are TCP checks on the HTTP port.
    Changed in tasks 1 and 2: the public metadata endpoint first chosen for the probes answers 404 until quarkus-oidc
    has reached the identity provider, and only a request to `/mcp` makes it try again. A liveness probe on it would
    restart pods whenever the identity provider is down at startup, and a readiness probe would never succeed
    afterwards, because an unready pod gets no requests.
- **Dependabot** gains the `docker` ecosystem for the Dockerfile, weekly, outside the groups. The chart has no
  dependencies, so it needs no `helm` entry.
- **Admin guide**: `docs/admin-guide.md` covers:
  - installing with Helm, with plain Docker or Podman, and from the zip;
  - configuration;
  - setting up the identity provider (Keycloak example) and midPoint;
  - reverse proxy and ingress;
  - getting Claude to the server, in three ways: (1) a public HTTPS endpoint for Claude's hosted connectors, with the
    callback URL, the "Your own OAuth client" sign-in method for Keycloak, Anthropic's outbound ranges, and the
    reminder that the identity provider must be reachable from them too; (2) remote mode on the intranet with clients
    that run on the user's machine (Claude Code); (3) local mode for each user;
  - audit log lines, upgrades, verifying a release, troubleshooting by the server's error messages, and a security
    checklist.

  The README keeps a short install section and links to the guide. Everything copied from Anthropic's documentation
  is dated, since it can change.
- **ADR 0007** records D1–D5 and the release design.

## Open questions (not blocking)

- Answered in tasks 1 and 2: with the identity provider unreachable, remote mode starts anyway. `/mcp` answers 500,
  not 401, and the metadata endpoint 404. Once the identity provider is back, the first request to `/mcp` recovers
  both; requests to the metadata endpoint alone don't. If it goes down later, both keep answering. The guide records
  it.
- Whether Claude Code calls a remote server from the user's machine (implied by its docs, not observed). It needs the
  Claude Code CLI on the dev machine, as in plan 0004.
- Claude's hosted connectors against a real deployment: possible after the first release, if the owner deploys one.
- MCP registry listing once it is GA; several replicas (D5 B); MCP Bundles (D3 B).
- From plan 0004, still waiting for the owner: reporting the session-binding gap to the Quarkus MCP extension.

## Tasks

- [x] 1. Image: Dockerfile (D1, D2) with the base image pinned by digest, OCI labels and JVM memory settings, plus
  `.dockerignore`; `dev/smoke-stdio.sh`; CI's build job builds the image for linux/amd64, runs the smoke test through
  `docker run -i`, and checks that remote mode without settings stops with its startup message. Record the image size
  and what the server writes to disk (for the read-only root filesystem). Dependabot `docker` entry. actionlint.
- [x] 2. Helm chart `charts/midpoint-mcp` (values, Secret and CA references, optional Ingress, restricted security
  context, probes, NOTES.txt), CI checks per D4. Check that `/mcp` and the metadata endpoint recover once the
  identity provider is reachable again, then choose the readiness probe.
- [x] 3. `quarkus-cyclonedx` and the release workflow: version check, build and test, zip, multi-platform image with
  SBOM, chart package, attestations, smoke tests of the zip and the pushed image, draft release with notes from the
  CHANGELOG, then publish. Dry run on the pull request. `docs/releasing.md`. actionlint.
- [x] 4. `docs/github-setup.md` and `docs/github/ruleset-main.json`: new required checks, immutable releases, public
  visibility for the GHCR image and chart packages (packages pushed from Actions start private). The owner runs these.
- [x] 5. `docs/admin-guide.md` as above.
- [x] 6. ADR 0007; README (install from a release, verifying a release, status M4), CHANGELOG, CLAUDE.md commands
  (image build, smoke test, chart checks), SECURITY.md (supported versions), `.claude/rules/github-workflows.md`
  (release and attestation rules).
- [x] 7. PR: CI green, including the release dry run, and the nightly green for all three versions.
- [x] 8. First release `v0.1.0`, after the merge and the owner's go-ahead (the owner pushes the tag). Then the release
  workflow is green; `gh attestation verify` passes for the zip, the image and the chart, and `gh release verify` for
  the release; and installing from the release by the README alone works: the zip and the image in local mode call
  `whoami` against the dev midPoint, and the chart from GHCR installs into kind.

## Verification

| Check | Command | Expected |
|---|---|---|
| Build and PR tests | `./mvnw verify` | `BUILD SUCCESS`, the CycloneDX SBOM in `server/target/`; no Docker needed |
| Image | `docker build` per the README, then `dev/smoke-stdio.sh docker run -i --rm <image>` | `ping` answers, stdout carries only MCP messages; the image runs as non-root |
| Chart | `dev/check-chart.sh` (`helm lint`, `kubeconform -strict`) | no errors, all resources valid for both Kubernetes versions |
| Chart in kind (D4 A) | `dev/kind-chart-test.sh <image>` in a kind cluster; `chart.yml` nightly | pod ready under the restricted pod security standard |
| Workflows | `actionlint` | no output, exit 0 |
| Release dry run | `release.yml` on the PR | everything builds and the smoke tests pass; nothing pushed |
| Release | tag `v0.1.0` (owner) | release published; `gh attestation verify` and `gh release verify` pass; README install works |

## Progress log

- 2026-12-14: Plan 0004 closed after PR #8 merged. Researched for this draft: Quarkus 4.0's container image,
  CycloneDX, management and health guides; base image manifests (platforms, user, JDK); GitHub artifact attestations
  and immutable releases; Helm 4, chart-testing and kubeconform; Anthropic's documentation on custom connectors, their
  outbound IP ranges, sign-in and callback URLs; Claude Code's MCP page; the MCPB manifest; the MCP registry (preview).
  Nothing built or run yet. Draft waits for the owner's decisions D1–D5.
- 2026-12-14: Owner approved the draft with the recommended options for D1–D5. Plan moved out of `drafts/`.
- 2026-12-14: Task 1 done. `server/Dockerfile` copies the tested `quarkus-app/` onto
  `gcr.io/distroless/java25-debian13:nonroot`, pinned by its index digest, with `COPY` steps only. Its JRE layer is
  Temurin 25.0.5.1, the same build as `eclipse-temurin:25-jre`. The image runs as 65532, starts in local mode, and
  passes `-XX:+DisplayVMOutputToStderr`, so JVM warnings can't reach stdout, and `-XX:MaxRAMPercentage=75`. The
  labels `version` and `revision` are left to the release workflow (task 3).
  - Size: 348 MB unpacked, of which the application is 22 MB in four layers, the dependencies first.
  - `dev/smoke-stdio.sh <command…>` sends `initialize`, calls `ping`, and fails if any stdout line is not a JSON-RPC
    message. It passes with the jar on Windows and with `docker run -i` (about 2 s each). It fails on a stray stdout
    line and on a server that never answers (after 60 s).
  - CI's build job builds the image after `./mvnw verify`, runs the smoke test through it, and checks that remote mode
    without its settings stops with `RemoteSettings`' message. With no settings at all, quarkus-oidc stops first
    (`quarkus.oidc.auth-server-url`), and without `OIDC_CLIENT_ID` quarkus-oidc-client does. So the check sets those
    two, as `RemoteStartupIT` does.
  - Running in remote mode, the server writes only `/tmp/hsperfdata_nonroot` and `/tmp/vertx-cache` (`docker diff`).
  - With the identity provider unreachable, remote mode starts, `/mcp` answers 500 and the metadata endpoint 404.
    The probe decision above changed because of this.
  - Dependabot gains the `docker` ecosystem for `/server`. actionlint is clean; `./mvnw verify` passes.
- 2026-12-15: Task 2 done. `charts/midpoint-mcp` (Deployment, Service, optional Ingress, NOTES) as decided above, with
  an `extraEnv` value for other Quarkus settings. Rendering fails with a clear message when a required value is
  missing, or when the Ingress is on and the path of `mcpPublicUrl` is not `/mcp`.
  - Recovery, tried with the packaged server and the dev Keycloak started late: the metadata endpoint stayed at 404 for
    30 seconds after Keycloak was up, until a request to `/mcp` got its 401; from then on it answered 200, also with
    Keycloak stopped again. Hence the TCP probes.
  - `dev/check-chart.sh` runs `helm lint --strict` and `kubeconform -strict` on both files in `charts/midpoint-mcp/ci/`
    for Kubernetes 1.35 and 1.37 (the oldest and newest supported on 2026-12-14). It runs on every pull request, in
    the new CI job "Helm chart". A misspelled field fails it.
  - `dev/kind-chart-test.sh <image>` installs the chart into kind in a namespace that enforces the `restricted`
    standard. It passed on kind 0.33 (Kubernetes 1.37): pod ready, no restarts. Without the `/tmp` volume the server
    crash-loops, and without `seccompProfile` the cluster reports a violation. The new workflow `chart.yml` runs it
    nightly and on pull requests that change the chart or the image.
  - Also tried in kind, not in CI: a CA ConfigMap with a valid certificate starts, one with junk stops the server with
    its message about the CA file. The Ingress is only validated against the schema, not tried with a controller.
  - actionlint is clean. No Java or POM change since task 1's `./mvnw verify`, so it was not run again. The two new CI
    jobs have not run on GitHub yet.
- 2026-12-15: Task 3 done. `release.yml` as decided above, and `docs/releasing.md`.
  - SBOM: CycloneDX 1.7 with 137 components. Together with `quarkus-run.jar`, which it describes, they are exactly the
    138 files in `quarkus-app/`, and their SHA-256 hashes match. The extension adds two small jars (22 KB) to the
    server; `/.well-known/sbom` answers 404.
  - The build job has read access only. The publish job runs no Maven and builds the image from the tested zip. It
    uses the `docker`, `helm` and `gh` commands, so the only actions in it are GitHub's own and `azure/setup-helm`.
    `gh release create` with files does the draft, upload and publish sequence itself. A release build uses no Maven
    cache.
  - Rehearsed locally by running the workflow's own `run` blocks at version 0.1.0, with a throwaway registry: version
    check (also a wrong tag and a missing changelog section, both refused), build, zip, SBOM, chart, the push of the
    two-platform image with its SBOM, the smoke test of the pushed digest, and the chart push. This found two bugs:
    a wrong key for the image digest, and a failure hidden inside `echo "$(…)"`, which would have left the digest
    empty.
  - Not rehearsed, because they need GitHub: the login to ghcr.io, the attestations and creating the release. They
    run for the first time with `v0.1.0` (task 8). The GitHub release comes last, so a failure there publishes no
    release. The arm64 image is built but never started.
  - actionlint is clean; `./mvnw verify` passes.
- 2026-12-15: Task 4 done. `ruleset-main.json` also requires "Helm chart"; apart from that it equals the live ruleset.
  "Build release" and "Chart on kind" run only for certain files, so they can't be required. `github-setup.md` gains
  the command to update the ruleset, immutable releases (off today), and public visibility for the two ghcr.io
  packages, which only the web UI can change. Nothing was changed on GitHub. For the owner: the ruleset after the PR
  is merged, immutable releases before the first tag, the packages after the first release.
- 2026-12-15: Task 5 done: `docs/admin-guide.md`. Tried for it with the image, a Keycloak 26.8 over HTTPS with a
  certificate from a throwaway CA, and real tokens:
  - Internal CA for the identity provider: works with a named TLS configuration. As environment variables the settings
    need their literal names (`quarkus.oidc-client.tls.tls-configuration-name`): `QUARKUS_OIDC_CLIENT_TLS_…` is read as
    the OIDC tenant "client" and stops the server. The unnamed default TLS configuration is not used for OIDC. A
    certificate for another host name is refused. The guide's Helm recipe for this ran in kind.
  - Reverse proxy: the 401's metadata link follows `Host`. `X-Forwarded-Host` counts only with the four proxy settings
    and from a trusted address.
  - The messages and audit lines for an unreachable midPoint, a wrong client secret, an unknown exchange audience and a
    token without the audience. Docker's hardened options (`--read-only --tmpfs /tmp --cap-drop ALL`).
  - Not tried: a login from Claude itself, an ingress controller, Podman. The guide says so for Claude and Podman.
  - For task 6: the README still calls the proxy settings and the identity provider's CA untested, and says every tool
    call writes an audit line; `ping` doesn't, because it never goes through `ToolCalls`.
- 2026-12-15: Task 6 done. ADR 0007. README: installing the 0.1.0 release comes first (zip or image for local mode), remote
  mode is a short section that links to the admin guide, which now holds its settings and requirements; building from
  source and the development midPoint follow. The two claims task 5 disproved are gone. CHANGELOG: the releases, and the
  "Changed" section folded into "Added", because nothing was released before; it becomes the notes of 0.1.0. CLAUDE.md
  commands, SECURITY.md and the workflow rules.
  - Every command added to CLAUDE.md was run. The README's Docker line for local mode was tried with a midPoint that
    doesn't exist, with and without a CA file; task 8 tries it against the dev midPoint. All links in the repository's
    Markdown files resolve.
  - The README describes the release 0.1.0, so tag it soon after the merge. No code changed since task 3's
    `./mvnw verify`.
- 2026-12-15: PR #9 opened; all 12 checks green on `62ac8df`, among them the first runs on GitHub of the release dry run,
  the chart in kind and the image steps, and the midPoint tests on 4.8, 4.10 and 4.11 (started by the new scripts in
  `dev/`). The owner's review found no blocking issues and left 10 inline comments and a note, all valid and all handled:
  - Chart: an Ingress without a host name in `mcpPublicUrl`, and empty Secret or CA keys, fail when rendering. Before,
    a missing host rendered an Ingress for every host.
  - `smoke-stdio.sh` stops waiting when `initialize` gets no answer and ends a hanging server after 120 seconds.
    `kind-chart-test.sh` takes untagged images, can run again on the same cluster and prints the log on a mismatch.
  - Workflows: the pushed image is pulled before its smoke test, CI prints the output when remote mode stops for another
    reason, and release artifacts are kept for 5 days.
  - Docs: `-D` for the identity provider's CA with the zip, the version in the README and the guide as a release step,
    the audit wording in NOTES.txt, and this plan's status in the index.
- 2026-12-15: Task 7 done. All checks green on `c7e18d4`, the release dry run and the midPoint tests on 4.8, 4.10 and 4.11
  among them; the owner merged PR #9. CI on `main` then failed once, because Maven Central answered 403, and passed when
  run again. The owner updated the ruleset and turned on immutable releases. The owner keeps the tag as the way to start
  a release, rather than a button in the Actions tab.
- 2026-12-15: Release commit for 0.1.0: the Maven version and the changelog heading; the README and the admin guide
  already named 0.1.0. At this version `./mvnw verify`, the smoke test of the jar and actionlint pass, and the release
  workflow's version step finds the notes.
- 2026-12-15: Task 8 done. PR #11 merged (`c18447e`), the owner pushed `v0.1.0`, and the release workflow was green on
  its first real run. The release is immutable and both ghcr.io packages are public. Checked against what was published:
  - `gh attestation verify` passes for the zip, the image and the chart, and for the SBOM of the zip and the image; all
    name `release.yml` at `v0.1.0` and commit `c18447e`. `gh release verify` passes.
  - The zip (Java 25) and the image, pulled without a login, call `whoami` against the dev midPoint 4.11 as
    `mcp.reader`. The image shared midPoint's network, because plain `http` is allowed only for the same machine.
  - The chart installs from ghcr.io into kind 0.33 with the admin guide's commands and `values.yaml`: pod ready under the
    `restricted` standard, no restarts.
  - Not tried: registering the server in Claude Code with the README's `claude mcp add` line, and starting the arm64 image.
- 2026-12-15: Found while preparing 0.2.0-SNAPSHOT: the release workflow wanted changelog entries for a snapshot too, but
  `[Unreleased]` is empty right after a release, so "Build release" would fail on every pull request that changes
  `pom.xml`. Now only a release version needs them. Plan closed.
