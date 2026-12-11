#!/usr/bin/env bash
# Triggers the seeded provisioning failures of plan 0003 in the dev midPoint, as administrator over REST. Run it once,
# after dev/wait-for-midpoint.sh. midPoint records a failure only for changes it executes, and only a resource whose
# schema it has can get that far, so the broken resources first work and are broken afterwards, as in real life.
# Expected: ldap.healthy and mcp.self get an account; the other ldap.* users fail (see dev/midpoint/).
# Usage: dev/seed-failures.sh [base-url] [timeout-seconds]
set -euo pipefail
base=${1:-http://localhost:8080/midpoint}/ws/rest
timeout=${2:-300}
admin='administrator:McpAdmin.2026'
oid=7d3c6e2a-4b1f-4c8e-9a10-000000000
deadline=$((SECONDS + timeout))

# wait_for <description> <command...>: retries the command until it succeeds or the deadline passes.
wait_for() {
  local what=$1
  shift
  until "$@"; do
    if [ "$SECONDS" -ge "$deadline" ]; then
      echo "$what: not done after ${timeout}s" >&2
      exit 1
    fi
    sleep 5
  done
}

# Testing a resource also stores its schema in midPoint. The LDAP server may still be starting. Responses are read
# into variables and matched in bash: a pipe into head or grep -q could end with SIGPIPE under pipefail.
resource_works() {
  local result
  result=$(curl -s --max-time 60 -u "$admin" -H 'Accept: application/json' -X POST "$base/resources/${oid}$1/test")
  # The first "status" is the whole test's.
  [[ $result =~ \"status\"\ *:\ *\"([a-z_]*)\" ]] && [ "${BASH_REMATCH[1]}" = success ]
}
for r in 201 202 203; do wait_for "test of resource ${oid}$r" resource_works $r; done

# modify <type/oid-suffix[?options]> <ok|any> <itemDelta XML>: PATCH as administrator, check the HTTP status.
modify() {
  local status
  status=$(curl -s --max-time 120 -o /dev/null -w '%{http_code}' -u "$admin" -X PATCH \
    -H 'Content-Type: application/xml' "$base/$1" --data-binary @- <<EOF
<objectModification xmlns="http://midpoint.evolveum.com/xml/ns/public/common/api-types-3"
    xmlns:c="http://midpoint.evolveum.com/xml/ns/public/common/common-3"
    xmlns:t="http://prism.evolveum.com/xml/ns/public/types-3"
    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:xsd="http://www.w3.org/2001/XMLSchema"
    xmlns:icfc="http://midpoint.evolveum.com/xml/ns/public/connector/icf-1/connector-schema-3"
    xmlns:cfg="http://midpoint.evolveum.com/xml/ns/public/connector/icf-1/bundle/com.evolveum.polygon.connector-ldap/com.evolveum.polygon.connector.ldap.LdapConnector">
  <itemDelta>$3</itemDelta>
</objectModification>
EOF
  )
  echo "$1: HTTP $status (expected: $2)"
  # midPoint answers a seeded failure with an error status, or with 204 when it keeps the operation for a retry; a login
  # problem or a missing object means the seed itself is broken.
  case $2:$status in ok:204) ;; any:000 | any:401 | any:404) return 1 ;; any:*) ;; *) return 1 ;; esac
}
config=c:connectorConfiguration/icfc:configurationProperties
replace() { echo "<t:modificationType>replace</t:modificationType><t:path>$config/$1</t:path><t:value$2</t:value>"; }
assignment() { echo "<t:modificationType>add</t:modificationType><t:path>c:assignment</t:path><t:value>$1</t:value>"; }
role() { assignment "<c:targetRef oid=\"${oid}$1\" type=\"c:RoleType\"/>"; }

# Break the two resources now that midPoint has their schema.
modify "resources/${oid}202" ok \
  "$(replace cfg:bindPassword ' xsi:type="t:ProtectedStringType"><t:clearValue>Mkr.Bind.Bad1</t:clearValue>')"
modify "resources/${oid}203" ok "$(replace cfg:port ' xsi:type="xsd:int">3899')"

modify "users/${oid}107" ok "$(role 003)"  # ldap.healthy: account on ldap-main
modify "users/${oid}102" ok "$(role 003)"  # mcp.self: account on ldap-main, readable by its owner only
modify "users/${oid}108" any "$(role 003)" # ldap.duplicate: its uid already exists in LDAP
modify "users/${oid}110" any "$(role 004)" # ldap.badcreds: the bind password is wrong now
down="<c:resourceRef oid=\"${oid}203\" type=\"c:ResourceType\"/><c:kind>account</c:kind><c:intent>default</c:intent>"
modify "users/${oid}111" any "$(assignment "<c:construction>$down</c:construction>")" # ldap.down: direct construction

# ldap.mapping: a broken mapping fails before anything is executed, so an interactive change leaves no record. Add the
# role raw, as if it broke after it was assigned, and let a recompute task hit the failure.
modify "users/${oid}109?options=raw" ok "$(role 005)"
status=$(curl -s --max-time 60 -o /dev/null -w '%{http_code}' -u "$admin" -X POST -H 'Content-Type: application/xml' \
  "$base/tasks" --data-binary @- <<EOF
<task xmlns="http://midpoint.evolveum.com/xml/ns/public/common/common-3"
    xmlns:q="http://prism.evolveum.com/xml/ns/public/query-3" oid="${oid}301">
  <name>Recompute ldap.mapping (midpoint-mcp seed)</name>
  <ownerRef oid="00000000-0000-0000-0000-000000000002" type="UserType"/>
  <executionState>runnable</executionState>
  <activity>
    <work>
      <recomputation>
        <objects>
          <type>UserType</type>
          <query><q:filter><q:text>name = "ldap.mapping"</q:text></q:filter></query>
        </objects>
      </recomputation>
    </work>
  </activity>
</task>
EOF
)
echo "recompute task: HTTP $status (expected: 201 or 202)"
case $status in 201 | 202) ;; *) exit 1 ;; esac
task_closed() {
  local task
  task=$(curl -s --max-time 30 -u "$admin" -H 'Accept: application/json' "$base/tasks/${oid}301")
  [[ $task =~ \"executionState\"\ *:\ *\"closed\" ]]
}
wait_for "recompute task" task_closed
echo "seeded provisioning failures"
