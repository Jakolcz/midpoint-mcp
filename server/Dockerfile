# midpoint-mcp server image (plan 0005, ADR 0007). Build after ./mvnw verify, with server/ as the context:
#   docker build -t midpoint-mcp server
# It copies the tested quarkus-app/ directory unchanged; there is no RUN step, so other platforms need no emulation.
# Default: local mode over stdio (docker run -i). Remote mode: -e QUARKUS_PROFILE=remote.

# No shell or package manager, runs as 65532; the digest is the multi-platform index, kept current by Dependabot.
FROM gcr.io/distroless/java25-debian13:nonroot@sha256:1824306a43ade0e23658a606e8b6bd4422778a5e5d437cfc7c4035dce32396ca

LABEL org.opencontainers.image.title="midpoint-mcp" \
      org.opencontainers.image.description="Read-only MCP server that helps AI assistants diagnose provisioning problems in midPoint" \
      org.opencontainers.image.source="https://github.com/Jakolcz/midpoint-mcp" \
      org.opencontainers.image.licenses="Apache-2.0"

# Dependencies first: they change less often than the application, so their layer is reused between versions.
COPY target/quarkus-app/lib/ /app/lib/
COPY target/quarkus-app/*.jar /app/
COPY target/quarkus-app/app/ /app/app/
COPY target/quarkus-app/quarkus/ /app/quarkus/

EXPOSE 8080
# VM messages to stderr: in local mode stdout carries only MCP messages.
ENTRYPOINT ["java", "-XX:+DisplayVMOutputToStderr", "-XX:MaxRAMPercentage=75", "-jar", "/app/quarkus-run.jar"]
