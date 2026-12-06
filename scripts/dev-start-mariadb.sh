#!/usr/bin/env bash
# Start (or reuse) a local MariaDB container for dev/test iterations.
#
# Usage:
#   ./scripts/dev-start-mariadb.sh
#   CONTAINER_CMD=podman-host ./scripts/dev-start-mariadb.sh   # Flatpak
#   CONTAINER_CMD=docker ./scripts/dev-start-mariadb.sh
#
# Prints JDBC_URL/DB_USER/DB_PASS on success. Leaves the container running.
# Stop/remove with: ./scripts/dev-stop.sh
set -euo pipefail

CONTAINER_CMD=${CONTAINER_CMD:-}
MARIADB_IMAGE=${MARIADB_IMAGE:-mariadb:11}
CONTAINER_NAME=${CONTAINER_NAME:-kvdb-dev-mariadb}
HOST_PORT=${HOST_PORT:-3307}
DB_NAME=${DB_NAME:-secrets}
DB_USER=${DB_USER:-secrets}
DB_PASS=${DB_PASS:-secrets}
DB_ROOT_PASS=${DB_ROOT_PASS:-root}

log() { printf '%s\n' "$*"; }
err() { printf 'ERROR: %s\n' "$*" >&2; }

detect_container_cmd() {
  if [[ -n "${CONTAINER_CMD}" ]]; then
    if ! command -v "${CONTAINER_CMD}" >/dev/null 2>&1; then
      err "CONTAINER_CMD='${CONTAINER_CMD}' is not executable or not on PATH."
      return 1
    fi
    if ! "${CONTAINER_CMD}" info >/dev/null 2>&1; then
      err "Container runtime '${CONTAINER_CMD}' is installed but not usable (is the daemon running?)."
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

  err "No usable container runtime found. Install/start podman or docker, or set CONTAINER_CMD (e.g. CONTAINER_CMD=podman-host)."
  return 1
}

wait_for_container_cmd() {
  local timeout="$1" label="$2"
  shift 2
  local waited=0
  while ((waited < timeout)); do
    if "${CONTAINER_CMD}" exec "${CONTAINER_NAME}" "$@" >/dev/null 2>&1; then
      log "${label} is ready (after ${waited}s)."
      return 0
    fi
    sleep 1
    waited=$((waited + 1))
  done
  err "${label} did not become ready within ${timeout}s."
  "${CONTAINER_CMD}" logs --tail 50 "${CONTAINER_NAME}" >&2 || true
  return 1
}

detect_container_cmd
log "Container runtime: ${CONTAINER_CMD}"

if "${CONTAINER_CMD}" container inspect "${CONTAINER_NAME}" >/dev/null 2>&1; then
  running="$("${CONTAINER_CMD}" inspect -f '{{.State.Running}}' "${CONTAINER_NAME}" 2>/dev/null || echo false)"
  if [[ "${running}" != "true" ]]; then
    log "Starting existing container ${CONTAINER_NAME}..."
    "${CONTAINER_CMD}" start "${CONTAINER_NAME}" >/dev/null
  else
    log "Reusing running container ${CONTAINER_NAME}."
  fi
else
  log "Starting ${MARIADB_IMAGE} as ${CONTAINER_NAME} on 127.0.0.1:${HOST_PORT}..."
  "${CONTAINER_CMD}" run -d --name "${CONTAINER_NAME}" \
    -e MARIADB_USER="${DB_USER}" \
    -e MARIADB_PASSWORD="${DB_PASS}" \
    -e MARIADB_DATABASE="${DB_NAME}" \
    -e MARIADB_ROOT_PASSWORD="${DB_ROOT_PASS}" \
    -p "127.0.0.1:${HOST_PORT}:3306" \
    "${MARIADB_IMAGE}" >/dev/null
fi

wait_for_container_cmd 90 "MariaDB" \
  sh -c "healthcheck.sh --connect --innodb_initialized >/dev/null && mariadb -u${DB_USER} -p${DB_PASS} ${DB_NAME} -e 'SELECT 1' >/dev/null"

JDBC_URL="jdbc:mariadb://localhost:${HOST_PORT}/${DB_NAME}"
log "JDBC_URL=${JDBC_URL}"
log "DB_USER=${DB_USER}"
log "DB_PASS=${DB_PASS}"
export JDBC_URL DB_USER DB_PASS CONTAINER_CMD CONTAINER_NAME
