# Releasing

Pushing a tag `vX.Y.Z` runs [`release.yml`](../.github/workflows/release.yml). It builds and tests that commit, then
publishes:

- the image `ghcr.io/jakolcz/midpoint-mcp:X.Y.Z` (amd64 and arm64);
- the chart `oci://ghcr.io/jakolcz/charts/midpoint-mcp`, version `X.Y.Z`;
- the GitHub release with `midpoint-mcp-X.Y.Z.zip` and its SBOM `midpoint-mcp-X.Y.Z.cdx.json`.

The examples below release 0.1.0.

The first release also needs two settings from [github-setup.md](github-setup.md): turn on immutable releases before
you tag (section 6), and make the two new packages public afterwards (section 7).

## 1. Release commit

On a branch:

1. Set the version: `./mvnw versions:set -DnewVersion=0.1.0 -DgenerateBackupPoms=false`
2. In `CHANGELOG.md`, add the heading `## [0.1.0] - YYYY-MM-DD` right below `## [Unreleased]`, so that the entries
   belong to the new version. They become the release notes.
3. In `README.md` and `docs/admin-guide.md`, put the new version into the install and verify examples.

Open a pull request. Because it changes `pom.xml`, the release workflow's "Build release" job runs as a dry run: it
checks the changelog, builds everything and publishes nothing. Merge when it is green.

## 2. Tag

```shell
git fetch origin
git tag v0.1.0 origin/main
git push origin v0.1.0
```

The workflow stops before publishing anything if the tag doesn't match the Maven version.

## 3. Check

```shell
gh release download v0.1.0 -R Jakolcz/midpoint-mcp
gh attestation verify midpoint-mcp-0.1.0.zip -R Jakolcz/midpoint-mcp
gh attestation verify oci://ghcr.io/jakolcz/midpoint-mcp:0.1.0 -R Jakolcz/midpoint-mcp
gh attestation verify oci://ghcr.io/jakolcz/charts/midpoint-mcp:0.1.0 -R Jakolcz/midpoint-mcp
gh release verify v0.1.0 -R Jakolcz/midpoint-mcp
```

Until the packages are public, the two `oci://` checks need `docker login ghcr.io` first. The last command needs
immutable releases to be on.

## 4. Next version

In a new pull request: `./mvnw versions:set -DnewVersion=0.2.0-SNAPSHOT -DgenerateBackupPoms=false`

## When the workflow fails

The GitHub release is published last, so until then the version can be repeated:

- A passing problem, such as a registry timeout: re-run the failed jobs.
- A problem in the code: delete the tag (`git push --delete origin v0.1.0` and `git tag -d v0.1.0`), fix it through a
  pull request, and tag again. If the image or chart was already pushed, the new run replaces it.

Once the GitHub release is published, don't reuse its version: immutable releases forbid it, and someone may already
have installed it. Release the next patch version instead.
