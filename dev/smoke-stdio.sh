#!/usr/bin/env bash
# Starts the server over stdio, as an assistant does, and calls ping. Fails when the server doesn't answer, or when its
# stdout carries anything but MCP messages, which would break every stdio client. Needs no midPoint.
# Usage: dev/smoke-stdio.sh <command> [args...]
#   dev/smoke-stdio.sh java -jar server/target/quarkus-app/quarkus-run.jar
#   dev/smoke-stdio.sh docker run -i --rm midpoint-mcp
set -euo pipefail
[ $# -gt 0 ] || { echo "Usage: $0 <command> [args...]" >&2; exit 2; }
out=$(mktemp)
trap 'rm -f "$out"' EXIT

# Waits up to $2 seconds for the response with id $1 on the server's stdout.
await() {
  local deadline=$((SECONDS + $2))
  until grep -q "\"id\":$1[,}]" "$out"; do
    [ "$SECONDS" -lt "$deadline" ] || return 1
    sleep 0.5
  done
}

# Bounds a server that doesn't end when its stdin closes. macOS has no timeout command.
bounded() {
  if command -v timeout >/dev/null; then timeout -k 10 120 "$@"; else "$@"; fi
}

# stdin stays open until the answers are in; closing it then ends the server. Its exit status doesn't matter here.
{
  echo '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"smoke-stdio","version":"1"}}}'
  await 1 60 || exit 0
  echo '{"jsonrpc":"2.0","method":"notifications/initialized"}'
  echo '{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"ping","arguments":{}}}'
  await 2 30 || true
} | bounded "$@" >"$out" || true

fail() {
  echo "smoke-stdio: $1. The server's stdout was:" >&2
  cat "$out" >&2
  exit 1
}
if grep -qv '^{.*"jsonrpc":"2.0".*}$' "$out"; then
  fail "stdout has a line that is not an MCP message"
fi
grep -q '"id":1[,}]' "$out" || fail "no answer to initialize"
grep '"id":2[,}]' "$out" | grep -q '"message":"pong"' || fail "ping did not answer pong"
echo "smoke-stdio: ping answered over stdio; stdout carried only MCP messages"
