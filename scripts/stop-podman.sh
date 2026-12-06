#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
podman kube down "${ROOT}/scripts/k8s/deployment.yaml" >/dev/null 2>&1 || true
echo "Stopped java-db-sealed-sets pod."
