#!/usr/bin/env bash
# Lints the Helm chart and validates what it renders, for every values file in charts/midpoint-mcp/ci/, against the
# oldest and newest Kubernetes minor versions that upstream supports (2026-12; see https://kubernetes.io/releases/).
# Usage: dev/check-chart.sh    (needs helm and docker, but no cluster)
set -euo pipefail
kubeconform=ghcr.io/yannh/kubeconform:v0.8.0@sha256:faffaf43f95aa6425306e1ab8d6fcad72acb9049158f38e574c085ea1ec0f64e
for values in charts/midpoint-mcp/ci/*-values.yaml; do
  helm lint --strict charts/midpoint-mcp -f "$values"
  for version in 1.35.0 1.37.0; do
    echo "$values, Kubernetes $version:"
    helm template mcp charts/midpoint-mcp -f "$values" |
      docker run --rm -i "$kubeconform" -strict -summary -kubernetes-version "$version" -
  done
done
