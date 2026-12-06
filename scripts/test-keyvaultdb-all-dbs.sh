#!/usr/bin/env bash
# Run the Key Vault DB sample test suite against one or more databases.
#
# Usage:
#   ./scripts/test-keyvaultdb-all-dbs.sh                      # h2, postgres, mariadb, mysql, mssql, oracle
#   DBS="h2 postgres" ./scripts/test-keyvaultdb-all-dbs.sh    # subset
#   KEEP_CONTAINERS=1 ./scripts/test-keyvaultdb-all-dbs.sh     # leave DB containers running
#   CLEAN= ./scripts/test-keyvaultdb-all-dbs.sh                # skip `mvn clean` (fresh CI runners)
#   CI=true DBS=mysql MVN_CMD=mvn ./scripts/test-keyvaultdb-all-dbs.sh
#   CONTAINER_CMD=podman-host ./scripts/test-keyvaultdb-all-dbs.sh
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "${ROOT}/examples/key-vault-db-sample"

MVN_CMD=${MVN_CMD:-${ROOT}/mvnw}
DBS=${DBS:-"h2 postgres mariadb mysql mssql oracle"}
CI=${CI:-false}
# Use `-` (not `:-`) so an explicit `CLEAN=` in CI expands to no argument.
CLEAN=${CLEAN-clean}
KEEP_CONTAINERS=${KEEP_CONTAINERS:-0}
CONTAINER_CMD=${CONTAINER_CMD:-}

CONTAINERS=()
declare -A RESULTS=()

log() { printf '%s\n' "$*"; }
err() { printf 'ERROR: %s\n' "$*" >&2; }

cleanup() {
    local container
    for container in "${CONTAINERS[@]:-}"; do
        [[ -n "${container}" ]] || continue
        if [[ "${KEEP_CONTAINERS}" == "1" ]]; then
            log "Keeping container ${container} (KEEP_CONTAINERS=1)"
        else
            "${CONTAINER_CMD}" rm -f "${container}" >/dev/null 2>&1 || true
        fi
    done
}
trap cleanup EXIT

is_ci() { [[ "${CI}" == "true" || "${CI}" == "1" ]]; }

detect_container_cmd() {
    if [[ -n "${CONTAINER_CMD}" ]]; then
        if ! command -v "${CONTAINER_CMD}" >/dev/null 2>&1; then
            err "CONTAINER_CMD='${CONTAINER_CMD}' is not executable or not on PATH."
            return 1
        fi
        if ! "${CONTAINER_CMD}" info >/dev/null 2>&1; then
            err "Container runtime '${CONTAINER_CMD}' is installed but not usable."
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

wait_healthy() {
    local container="$1"; shift
    local timeout="${1:-120}"; shift
    local i=0
    while (( i < timeout )); do
        if "${CONTAINER_CMD}" exec "${container}" "$@" >/dev/null 2>&1; then
            return 0
        fi
        sleep 2
        i=$((i+2))
    done
    return 1
}

run_mvn() {
    local db_kind="$1" url="$2" user="$3" pass="$4"
    local -a mvn
    read -r -a mvn <<< "${MVN_CMD}"
    log "Running tests against ${db_kind} (${url})..."
    "${mvn[@]}" -B ${CLEAN} test \
        -Dquarkus.datasource.devservices.enabled=false \
        -Dquarkus.datasource.db-kind="${db_kind}" \
        -Dquarkus.datasource.jdbc.url="${url}" \
        -Dquarkus.datasource.username="${user}" \
        -Dquarkus.datasource.password="${pass}"
}

start_container() {
    local name="$1"; shift
    CONTAINERS+=("${name}")
    "${CONTAINER_CMD}" rm -f "${name}" >/dev/null 2>&1 || true
    if ! "${CONTAINER_CMD}" run -d --name "${name}" "$@" >/dev/null; then
        err "Failed to start container ${name}"
        return 1
    fi
}

# H2
run_h2() {
    run_mvn "h2" "jdbc:h2:mem:kv;DB_CLOSE_DELAY=-1" "sa" ""
}

# Postgres
run_postgres() {
    local port
    port=$(shuf -i 55432-55999 -n 1)
    local name="kvdb-sample-postgres"
    start_container "${name}" \
        -e POSTGRES_USER=secrets -e POSTGRES_PASSWORD=secrets -e POSTGRES_DB=secrets \
        -p "${port}:5432" docker.io/library/postgres:16 || return 1
    if ! wait_healthy "${name}" 120 pg_isready -U secrets -d secrets; then
        err "PostgreSQL container did not become healthy"
        return 1
    fi
    run_mvn "postgresql" "jdbc:postgresql://localhost:${port}/secrets" "secrets" "secrets"
}

# MariaDB
run_mariadb() {
    local port
    port=$(shuf -i 33060-33999 -n 1)
    local name="kvdb-sample-mariadb"
    start_container "${name}" \
        -e MARIADB_USER=secrets -e MARIADB_PASSWORD=secrets -e MARIADB_DATABASE=secrets -e MARIADB_ROOT_PASSWORD=root \
        -p "${port}:3306" docker.io/library/mariadb:11 || return 1
    if ! wait_healthy "${name}" 180 healthcheck.sh --connect --innodb_initialized; then
        err "MariaDB container did not become healthy"
        return 1
    fi
    run_mvn "mariadb" "jdbc:mariadb://localhost:${port}/secrets" "secrets" "secrets"
}

# MySQL
run_mysql() {
    local port
    port=$(shuf -i 33060-33999 -n 1)
    local name="kvdb-sample-mysql"
    start_container "${name}" \
        -e MYSQL_ROOT_PASSWORD=root -e MYSQL_DATABASE=secrets -e MYSQL_USER=secrets -e MYSQL_PASSWORD=secrets \
        -p "${port}:3306" docker.io/library/mysql:8.4 || return 1
    if ! wait_healthy "${name}" 180 mysqladmin ping -h 127.0.0.1 -uroot -proot; then
        err "MySQL container did not become healthy"
        return 1
    fi
    run_mvn "mysql" "jdbc:mysql://localhost:${port}/secrets" "secrets" "secrets"
}

# MSSQL
run_mssql() {
    local port
    port=$(shuf -i 14330-14399 -n 1)
    local name="kvdb-sample-mssql"
    start_container "${name}" \
        -e ACCEPT_EULA=Y -e MSSQL_PID=Developer -e MSSQL_SA_PASSWORD='Str0ng!Passw0rd' \
        -p "${port}:1433" mcr.microsoft.com/mssql/server:2022-latest || return 1
    local sqlcmd=/opt/mssql-tools18/bin/sqlcmd
    local tries=0
    while (( tries < 60 )); do
        if "${CONTAINER_CMD}" exec "${name}" bash -c "command -v ${sqlcmd} >/dev/null 2>&1 && ${sqlcmd} -S localhost -U sa -P 'Str0ng!Passw0rd' -C -Q 'SELECT 1' >/dev/null 2>&1" >/dev/null 2>&1; then
            break
        fi
        if "${CONTAINER_CMD}" exec "${name}" bash -c "sqlcmd -S localhost -U sa -P 'Str0ng!Passw0rd' -C -Q 'SELECT 1' >/dev/null 2>&1" >/dev/null 2>&1; then
            break
        fi
        sleep 2
        tries=$((tries+1))
    done
    # Ensure the target database exists (SQL Server containers start with master only).
    if "${CONTAINER_CMD}" exec "${name}" bash -c "command -v ${sqlcmd} >/dev/null 2>&1" >/dev/null 2>&1; then
        "${CONTAINER_CMD}" exec "${name}" "${sqlcmd}" -S localhost -U sa -P 'Str0ng!Passw0rd' -C -Q "IF DB_ID('secrets') IS NULL CREATE DATABASE secrets;" >/dev/null 2>&1 || true
    else
        "${CONTAINER_CMD}" exec "${name}" sqlcmd -S localhost -U sa -P 'Str0ng!Passw0rd' -C -Q "IF DB_ID('secrets') IS NULL CREATE DATABASE secrets;" >/dev/null 2>&1 || true
    fi
    sleep 3
    run_mvn "mssql" "jdbc:sqlserver://localhost:${port};databaseName=secrets;encrypt=false;trustServerCertificate=true" "sa" "Str0ng!Passw0rd"
}

# Oracle
run_oracle() {
    local port
    port=$(shuf -i 15210-15299 -n 1)
    local name="kvdb-sample-oracle"
    start_container "${name}" \
        -e ORACLE_PASSWORD=secrets -e APP_USER=secrets -e APP_USER_PASSWORD=secrets \
        -p "${port}:1521" docker.io/gvenzl/oracle-free:23-slim-faststart || return 1
    if ! wait_healthy "${name}" 300 healthcheck.sh; then
        # fallback: try sqlplus
        local tries=0
        while (( tries < 60 )); do
            if "${CONTAINER_CMD}" exec "${name}" bash -c "echo 'SELECT 1 FROM DUAL;' | sqlplus -s secrets/secrets@FREEPDB1 >/dev/null 2>&1" >/dev/null 2>&1; then
                break
            fi
            sleep 5
            tries=$((tries+1))
        done
    fi
    run_mvn "oracle" "jdbc:oracle:thin:@localhost:${port}/FREEPDB1" "secrets" "secrets"
}

detect_container_cmd || exit 1

FAIL=0
for db in ${DBS}; do
    log "===== ${db} ====="
    case "${db}" in
        h2) run_h2 ;;
        postgres|postgresql) run_postgres ;;
        mariadb) run_mariadb ;;
        mysql) run_mysql ;;
        mssql) run_mssql ;;
        oracle) run_oracle ;;
        *) err "Unknown DB '${db}'"; FAIL=1; continue ;;
    esac
    status=$?
    if (( status != 0 )); then
        err "${db} FAILED"
        FAIL=1
    else
        log "${db} PASSED"
    fi
    RESULTS["${db}"]=$status
    # remove container after each db unless keep
    if [[ "${KEEP_CONTAINERS}" != "1" ]]; then
        # remove last started? We'll remove all known containers for this run? Keep list; instead remove by name patterns
        :
    fi
done

log "===== Summary ====="
for db in ${DBS}; do
    if [[ "${RESULTS[$db]:-1}" == "0" ]]; then
        log "  ${db}: PASS"
    else
        log "  ${db}: FAIL"
    fi
done

exit ${FAIL}
