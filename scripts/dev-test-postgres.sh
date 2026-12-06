#!/usr/bin/env bash
# Run the test suite against a local dev PostgreSQL container (fixed port).
#
# Ensures the dev container is running, then executes:
#   ./mvnw -B clean test  (with PostgreSQL JDBC overrides)
#
# Usage:
#   ./scripts/dev-test-postgres.sh
#   CONTAINER_CMD=podman-host ./scripts/dev-test-postgres.sh   # Flatpak
#   STOP_AFTER=1 ./scripts/dev-test-postgres.sh                # stop container after tests
#
# The container is left running by default for fast iterations.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "${ROOT}/examples/key-vault-db-rest"

CONTAINER_CMD=${CONTAINER_CMD:-}
STOP_AFTER=${STOP_AFTER:-0}
MVN_CMD=${MVN_CMD:-${ROOT}/mvnw}
DB_KIND=postgresql
JDBC_URL=${JDBC_URL:-jdbc:postgresql://localhost:55432/secrets}
DB_USER=${DB_USER:-secrets}
DB_PASS=${DB_PASS:-secrets}
CONTAINER_NAME=kvdb-dev-postgres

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

cleanup() {
  local status=$?
  if [[ "${STOP_AFTER}" == "1" ]]; then
    if [[ -n "${CONTAINER_CMD}" ]]; then
      log "Stopping ${CONTAINER_NAME} (STOP_AFTER=1)..."
      "${CONTAINER_CMD}" rm -f "${CONTAINER_NAME}" >/dev/null 2>&1 || true
    else
      log "STOP_AFTER=1 requested but CONTAINER_CMD is unknown; leaving ${CONTAINER_NAME}."
    fi
  else
    log "Leaving ${CONTAINER_NAME} running (use STOP_AFTER=1 or ./scripts/dev-stop.sh to stop it)."
  fi
  exit "${status}"
}
trap cleanup EXIT

detect_container_cmd
export CONTAINER_CMD

# Ensure container is up.
"${ROOT}/scripts/dev-start-postgres.sh"

read -r -a mvn <<< "${MVN_CMD}"
log ""
log "Running tests against PostgreSQL (${JDBC_URL})..."
printf 'Command    :'
printf ' %q' "${mvn[@]}" -B clean test \
  -Dquarkus.datasource.devservices.enabled=false \
  -Dquarkus.datasource.db-kind="${DB_KIND}" \
  -Dquarkus.datasource.jdbc.url="${JDBC_URL}" \
  -Dquarkus.datasource.username="${DB_USER}" \
  -Dquarkus.datasource.password="${DB_PASS}" \
  -Dquarkus.hibernate-orm.database.generation=none
printf '\n'

"${mvn[@]}" -B clean test \
  -Dquarkus.datasource.devservices.enabled=false \
  -Dquarkus.datasource.db-kind="${DB_KIND}" \
  -Dquarkus.datasource.jdbc.url="${JDBC_URL}" \
  -Dquarkus.datasource.username="${DB_USER}" \
  -Dquarkus.datasource.password="${DB_PASS}" \
  -Dquarkus.hibernate-orm.database.generation=none
