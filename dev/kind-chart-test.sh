#!/usr/bin/env bash
# Installs the Helm chart into a kind cluster with a locally built image, in a namespace that enforces the restricted
# pod security standard, and checks that the pod becomes ready and stays up. The identity provider and midPoint are
# unreachable on purpose: remote mode starts without them. Tool calls through the chart are not tested here.
# Usage: dev/kind-chart-test.sh <image>    (needs kind, kubectl and helm; cluster $KIND_CLUSTER, default chart-testing)
set -euo pipefail
image=${1:?Usage: $0 <image>}
case ${image##*/} in *:*) ;; *) image=$image:latest ;; esac # only a colon after the last slash starts a tag
cluster=${KIND_CLUSTER:-chart-testing}
ns=midpoint-mcp-test
trap 'kubectl -n "$ns" get events --sort-by=.lastTimestamp | tail -20 >&2 || true' ERR

kind load docker-image "$image" --name "$cluster"
kubectl delete namespace "$ns" --ignore-not-found --wait=true # from an earlier run
kubectl create namespace "$ns"
kubectl label namespace "$ns" pod-security.kubernetes.io/enforce=restricted
kubectl -n "$ns" create secret generic midpoint-mcp-oidc --from-literal=client-secret=not-used
# A pod that breaks the restricted standard is never created, so --wait runs into its timeout.
helm install mcp charts/midpoint-mcp -n "$ns" --wait --timeout 3m -f charts/midpoint-mcp/ci/minimal-values.yaml \
  --set image.repository="${image%:*}" --set image.tag="${image##*:}" --set image.pullPolicy=Never

# Long enough for the liveness probe to restart a server that stopped listening.
sleep 40
restarts=$(kubectl -n "$ns" get pods -l app.kubernetes.io/instance=mcp \
  -o jsonpath='{.items[*].status.containerStatuses[*].restartCount}')
if [ "$restarts" != 0 ]; then
  kubectl -n "$ns" logs deploy/mcp-midpoint-mcp --previous >&2 || true
  echo "kind-chart-test: the pod restarted ($restarts)" >&2
  exit 1
fi
log=$(kubectl -n "$ns" logs deploy/mcp-midpoint-mcp)
if ! grep -q 'Profile remote activated' <<<"$log"; then
  echo "$log" >&2
  echo "kind-chart-test: the server is not in remote mode" >&2
  exit 1
fi
echo "kind-chart-test: pod ready under the restricted pod security standard, remote mode, no restarts"
