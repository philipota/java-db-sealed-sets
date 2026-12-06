#!/usr/bin/env bash
# Stop and remove the local dev DB containers started by dev-start-*.sh.
#
# Usage:
#   ./scripts/dev-stop.sh
#   CONTAINER_CMD=podman-host ./scripts/dev-stop.sh   # Flatpak
set -euo pipefail

CONTAINER_CMD=${CONTAINER_CMD:-}
NAMES=(kvdb-dev-postgres kvdb-dev-mariadb)

log() { printf '%s\n' "$*"; }
err() { printf 'ERROR: %s\n' "$*" >&2; }

detect_container_cmd() {
  if [[ -n "${CONTAINER_CMD}" ]]; then
    if ! command -v "${CONTAINER_CMD}" >/dev/null 2>&1; then
      err "CONTAINER_CMD='${CONTAINER_CMD}' is not executable or not on PATH."
      return 1
    fi
    return 0
  fi
  local candidate
  for candidate in podman docker; do
    if command -v "${candidate}" >/dev/null 2>&1 && "${candidate}" info >/dev/null 2>&1; then
      CONTAINER_CMD="${candidate}"
      return 0
    fi
  done
  err "No usable container runtime found. Set CONTAINER_CMD (e.g. CONTAINER_CMD=podman-host)."
  return 1
}

detect_container_cmd
log "Container runtime: ${CONTAINER_CMD}"

for name in "${NAMES[@]}"; do
  if "${CONTAINER_CMD}" container inspect "${name}" >/dev/null 2>&1; then
    log "Removing ${name}..."
    "${CONTAINER_CMD}" rm -f "${name}" >/dev/null
    log "Removed ${name}."
  else
    log "${name} not present (skipped)."
  fi
done
