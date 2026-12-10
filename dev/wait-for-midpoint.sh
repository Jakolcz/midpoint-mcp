#!/usr/bin/env bash
# Waits until the dev midPoint answers REST as a seeded user, which also proves the seed objects were imported.
# Usage: dev/wait-for-midpoint.sh [base-url] [timeout-seconds]
set -euo pipefail
base=${1:-http://localhost:8080/midpoint}
timeout=${2:-600}
deadline=$((SECONDS + timeout))
# Each probe is bounded, so a midPoint that accepts the connection but stalls can't outlast the deadline.
until [ "$(curl -s --connect-timeout 5 --max-time 10 -o /dev/null -w '%{http_code}' -u 'mcp.reader:McpDev.2026' "$base/ws/rest/self")" = 200 ]; do
  if [ "$SECONDS" -ge "$deadline" ]; then
    echo "midPoint at $base not ready after ${timeout}s" >&2
    exit 1
  fi
  sleep 5
done
echo "midPoint at $base is ready"
