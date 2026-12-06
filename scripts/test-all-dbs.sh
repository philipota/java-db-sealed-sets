#!/usr/bin/env bash
# Run the full integration-test suite against one or more databases with a
# single command, locally (Docker/Podman) and in GitHub Actions.
#
# Usage:
#   ./scripts/test-all-dbs.sh                     # h2, postgres, mariadb (REST)
#   DBS="mysql" ./scripts/test-all-dbs.sh          # only MySQL
#   DBS="h2" ./scripts/test-all-dbs.sh            # only H2
#   DBS="h2 postgres" ./scripts/test-all-dbs.sh   # subset
#   DBS="mssql" ./scripts/test-all-dbs.sh          # only MSSQL (starts its own container)
#   DBS="oracle" ./scripts/test-all-dbs.sh         # only Oracle (starts its own container)
#   SUITE=rest ./scripts/test-all-dbs.sh          # REST example suite (default)
#   SUITE=lib ./scripts/test-all-dbs.sh           # library JPA suite only
#   SUITE=both ./scripts/test-all-dbs.sh          # REST then library, one container
#   CLEAN= ./scripts/test-all-dbs.sh              # skip `mvn clean` (fresh CI runners)
#   KEEP_CONTAINERS=1 ./scripts/test-all-dbs.sh   # leave DB containers running
#   CI=true DBS=postgres MVN_CMD=mvn ./scripts/test-all-dbs.sh
#   CONTAINER_CMD=podman-host ./scripts/test-all-dbs.sh   # Flatpak/wrapper runtime
#
# SUITE=lib runs the library's own JPA tests against the selected database
# with -Dkvdb.test.db-kind/jdbc.url/username/password. For h2 the shared
# in-memory URL from prepare_h2 is passed, so all tests use one H2 database and
# isolate themselves with unique table prefixes. Running the JPA module directly
# without kvdb.test.jdbc-url keeps the default: one unique in-memory H2 database
# per test.
#
# Dev-friendly fixed-port scripts (leave containers running for fast iterations):
#   ./scripts/dev-start-postgres.sh   # postgres:16 on 127.0.0.1:55432 (kvdb-dev-postgres)
#   ./scripts/dev-start-mariadb.sh    # mariadb:11  on 127.0.0.1:3307  (kvdb-dev-mariadb)
#   ./scripts/dev-test-postgres.sh    # start + ./mvnw clean test against dev postgres
#   ./scripts/dev-test-mariadb.sh     # start + ./mvnw clean test against dev mariadb
#   ./scripts/dev-stop.sh             # stop/remove dev containers
#   STOP_AFTER=1 ./scripts/dev-test-postgres.sh           # stop dev container after tests
#
# Exit status is 1 if at least one database failed. H2 never needs a container
# runtime, so it remains runnable when Docker/Podman is unavailable.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
REST_MODULE="${ROOT}/examples/key-vault-db-rest"
LIB_TEST_MODULE="${ROOT}/lib/key-vault-db-jpa"

MVN_CMD=${MVN_CMD:-${ROOT}/mvnw}
DBS=${DBS:-h2 postgres mariadb}
SUITE=${SUITE:-rest}
CI=${CI:-false}
# Use `-` (not `:-`) so an explicit `CLEAN=` in CI expands to no argument.
CLEAN=${CLEAN-clean}
KEEP_CONTAINERS=${KEEP_CONTAINERS:-0}
CONTAINER_CMD=${CONTAINER_CMD:-}

case "${SUITE}" in
    rest|lib|both) ;;
    *)
        printf "ERROR: unsupported SUITE='%s'. Use rest, lib or both.\n" "${SUITE}" >&2
        exit 1
        ;;
esac

# Test-only credentials, deliberately non-secret.
DB_USER=secrets
DB_PASS=secrets
PG_IMAGE=${PG_IMAGE:-postgres:16}
MARIADB_IMAGE=${MARIADB_IMAGE:-mariadb:11}
MYSQL_IMAGE=${MYSQL_IMAGE:-mysql:8.4}
MSSQL_IMAGE=${MSSQL_IMAGE:-mcr.microsoft.com/mssql/server:2022-latest}
ORACLE_IMAGE=${ORACLE_IMAGE:-gvenzl/oracle-free:23-slim-faststart}

CONTAINERS=()
DB_ORDER=()
declare -A RESULTS=()

REPORT_STAGE="$(mktemp -d "${TMPDIR:-/tmp}/kvdb-reports.XXXXXX")"

log() { printf '%s\n' "$*"; }
err() { printf 'ERROR: %s\n' "$*" >&2; }

# shellcheck disable=SC2329 # invoked by the EXIT trap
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
    rm -rf "${REPORT_STAGE}"
}
trap cleanup EXIT

is_ci() {
    [[ "${CI}" == "true" || "${CI}" == "1" ]]
}

# Detect a usable container runtime once. A docker binary that is only a broken
# shim is rejected by the `info` probe.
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
    for candidate in docker podman; do
        if command -v "${candidate}" >/dev/null 2>&1 && "${candidate}" info >/dev/null 2>&1; then
            CONTAINER_CMD="${candidate}"
            log "Container runtime: ${CONTAINER_CMD}"
            return 0
        fi
    done
    return 1
}

# True when something is already listening on 127.0.0.1:<port>.
port_in_use() {
    (exec 3<>"/dev/tcp/127.0.0.1/$1") >/dev/null 2>&1
}

# Pick a free host port from 55432-55999. A small race with another process
# remains; the container start or the readiness wait reports a real conflict.
choose_free_port() {
    local port
    for _ in $(seq 1 50); do
        port=$((55432 + RANDOM % 568))
        if ! port_in_use "${port}"; then
            printf '%s' "${port}"
            return 0
        fi
    done
    return 1
}

# Wait until a TCP port accepts connections (used for CI service containers).
wait_for_tcp() {
    local host="$1" port="$2" timeout="$3" label="$4"
    local waited=0
    while ((waited < timeout)); do
        if (exec 3<>"/dev/tcp/${host}/${port}") >/dev/null 2>&1; then
            log "${label} is accepting connections on ${host}:${port} (after ${waited}s)."
            return 0
        fi
        sleep 1
        waited=$((waited + 1))
    done
    err "${label} did not accept connections on ${host}:${port} within ${timeout}s."
    return 1
}

# Wait until a command succeeds inside a container.
wait_for_container_cmd() {
    local container="$1" timeout="$2" label="$3"
    shift 3
    local waited=0
    while ((waited < timeout)); do
        if "${CONTAINER_CMD}" exec "${container}" "$@" >/dev/null 2>&1; then
            log "${label} is ready (after ${waited}s)."
            return 0
        fi
        sleep 1
        waited=$((waited + 1))
    done
    err "${label} did not become ready within ${timeout}s."
    return 1
}

stop_container() {
    local container="$1"
    [[ -n "${container}" ]] || return 0
    if [[ "${KEEP_CONTAINERS}" == "1" ]]; then
        log "Keeping container ${container} (KEEP_CONTAINERS=1)"
        return 0
    fi
    log "Stopping and removing container ${container}."
    "${CONTAINER_CMD}" rm -f "${container}" >/dev/null 2>&1 || true
}

# Start a database container, retrying when the chosen host port races with
# another process. Any leftover container with the same name is removed first.
# Usage: start_container_with_retry <name> <internal-port> <image> [docker args...]
# Sets CONTAINER_PORT on success.
start_container_with_retry() {
    local name="$1" internal_port="$2" image="$3"
    shift 3
    local -a extra=( "$@" )
    local attempt port output
    for attempt in 1 2 3; do
        port="$(choose_free_port)" || {
            err "Could not find a free host port in 55432-55999 for ${name}."
            return 1
        }
        CONTAINER_PORT="${port}"
        "${CONTAINER_CMD}" rm -f "${name}" >/dev/null 2>&1 || true
        log "Starting ${image} as ${name} on 127.0.0.1:${port}..."
        if output="$("${CONTAINER_CMD}" run -d --name "${name}" "${extra[@]}" \
            -p "127.0.0.1:${port}:${internal_port}" "${image}" 2>&1)"; then
            return 0
        fi
        if [[ "${output}" == *"address already in use"* ]]; then
            err "Host port ${port} is already in use; retrying ${name} (attempt ${attempt}/3)."
            "${CONTAINER_CMD}" rm -f "${name}" >/dev/null 2>&1 || true
            continue
        fi
        printf '%s\n' "${output}" >&2
        return 1
    done
    err "Failed to start ${name} after 3 attempts: ${output}"
    return 1
}

module_dir_for_suite() {
    case "$1" in
        lib) printf '%s' "${LIB_TEST_MODULE}" ;;
        rest) printf '%s' "${REST_MODULE}" ;;
        *) return 1 ;;
    esac
}

# Keep REST and library reports in distinct per-database directories.
report_dir_name() {
    local db="$1" suite="$2"
    case "${suite}" in
        rest) printf 'surefire-reports-%s' "${db}" ;;
        lib) printf 'surefire-reports-lib-%s' "${db}" ;;
        *) return 1 ;;
    esac
}

# Stage reports outside target/ because the next `mvn clean` deletes target/.
stage_reports() {
    local db="$1" suite="$2"
    local module_dir report_dir
    module_dir="$(module_dir_for_suite "${suite}")" || return 0
    report_dir="$(report_dir_name "${db}" "${suite}")" || return 0
    if [[ -d "${module_dir}/target/surefire-reports" ]]; then
        rm -rf "${REPORT_STAGE:?}/${db}/${suite}"
        mkdir -p "${REPORT_STAGE}/${db}"
        cp -R "${module_dir}/target/surefire-reports" "${REPORT_STAGE}/${db}/${suite}"
        rm -rf "${module_dir}/target/${report_dir}"
        cp -R "${module_dir}/target/surefire-reports" "${module_dir}/target/${report_dir}"
        log "Reports saved to ${module_dir#"${ROOT}/"}/target/${report_dir} (${suite})"
    else
        err "No ${suite} surefire reports produced for ${db} (${module_dir#"${ROOT}/"}/target/surefire-reports is missing)."
    fi
}

# Restore every staged report directory after the last `mvn clean`.
publish_reports() {
    local db suite module_dir report_dir
    for db in "${DB_ORDER[@]}"; do
        for suite in rest lib; do
            if [[ -d "${REPORT_STAGE}/${db}/${suite}" ]]; then
                module_dir="$(module_dir_for_suite "${suite}")" || continue
                report_dir="$(report_dir_name "${db}" "${suite}")" || continue
                rm -rf "${module_dir}/target/${report_dir}"
                cp -R "${REPORT_STAGE}/${db}/${suite}" \
                    "${module_dir}/target/${report_dir}"
            fi
        done
    done
}

# ---------------------------------------------------------------------------
# Database preparation
# ---------------------------------------------------------------------------

set_db_defaults() {
    DB_KIND=""
    JDBC_URL=""
    DB_USER="secrets"
    DB_PASS="secrets"
    CONTAINER_NAME=""
    CONTAINER_PORT=""
}

prepare_h2() {
    DB_KIND="h2"
    JDBC_URL="jdbc:h2:mem:test;DB_CLOSE_DELAY=-1"
    DB_USER="sa"
    DB_PASS="sa"
}

prepare_postgres() {
    DB_KIND="postgresql"
    DB_USER="secrets"
    DB_PASS="secrets"

    if is_ci; then
        JDBC_URL="jdbc:postgresql://localhost:5432/secrets"
        wait_for_tcp localhost 5432 60 "PostgreSQL service" || return 1
        return 0
    fi

    if ! detect_container_cmd; then
        err "PostgreSQL needs Docker or Podman when CI=false."
        err "Install/start Docker or Podman, set CONTAINER_CMD, or run DBS=h2 ./scripts/test-all-dbs.sh."
        return 1
    fi

    CONTAINER_NAME="kvdb-pg-$$"
    CONTAINERS+=("${CONTAINER_NAME}")

    if ! start_container_with_retry "${CONTAINER_NAME}" 5432 "${PG_IMAGE}" \
        -e POSTGRES_USER=secrets \
        -e POSTGRES_PASSWORD=secrets \
        -e POSTGRES_DB=secrets; then
        err "Failed to start PostgreSQL container ${CONTAINER_NAME}."
        stop_container "${CONTAINER_NAME}"
        return 1
    fi

    if ! wait_for_container_cmd "${CONTAINER_NAME}" 60 "PostgreSQL" \
        sh -c 'pg_isready -U secrets -d secrets >/dev/null && psql -U secrets -d secrets -c "SELECT 1" >/dev/null'; then
        "${CONTAINER_CMD}" logs --tail 50 "${CONTAINER_NAME}" >&2 || true
        stop_container "${CONTAINER_NAME}"
        return 1
    fi

    JDBC_URL="jdbc:postgresql://localhost:${CONTAINER_PORT}/secrets"
}

prepare_mariadb() {
    DB_KIND="mariadb"
    DB_USER="secrets"
    DB_PASS="secrets"

    if is_ci; then
        JDBC_URL="jdbc:mariadb://localhost:3306/secrets"
        wait_for_tcp localhost 3306 90 "MariaDB service" || return 1
        return 0
    fi

    if ! detect_container_cmd; then
        err "MariaDB needs Docker or Podman when CI=false."
        err "Install/start Docker or Podman, set CONTAINER_CMD, or run DBS=h2 ./scripts/test-all-dbs.sh."
        return 1
    fi

    CONTAINER_NAME="kvdb-mariadb-$$"
    CONTAINERS+=("${CONTAINER_NAME}")

    if ! start_container_with_retry "${CONTAINER_NAME}" 3306 "${MARIADB_IMAGE}" \
        -e MARIADB_USER=secrets \
        -e MARIADB_PASSWORD=secrets \
        -e MARIADB_DATABASE=secrets \
        -e MARIADB_ROOT_PASSWORD=root; then
        err "Failed to start MariaDB container ${CONTAINER_NAME}."
        stop_container "${CONTAINER_NAME}"
        return 1
    fi

    if ! wait_for_container_cmd "${CONTAINER_NAME}" 90 "MariaDB" \
        sh -c 'healthcheck.sh --connect --innodb_initialized >/dev/null && mariadb -usecrets -psecrets secrets -e "SELECT 1" >/dev/null'; then
        "${CONTAINER_CMD}" logs --tail 50 "${CONTAINER_NAME}" >&2 || true
        stop_container "${CONTAINER_NAME}"
        return 1
    fi

    JDBC_URL="jdbc:mariadb://localhost:${CONTAINER_PORT}/secrets"
}

prepare_mysql() {
    DB_KIND="mysql"
    DB_USER="secrets"
    DB_PASS="secrets"

    if is_ci; then
        JDBC_URL="jdbc:mysql://localhost:3307/secrets"
        wait_for_tcp localhost 3307 90 "MySQL service" || return 1
        return 0
    fi

    if ! detect_container_cmd; then
        err "MySQL needs Docker or Podman when CI=false."
        err "Install/start Docker or Podman, set CONTAINER_CMD, or run DBS=h2 ./scripts/test-all-dbs.sh."
        return 1
    fi

    CONTAINER_NAME="kvdb-mysql-$$"
    CONTAINERS+=("${CONTAINER_NAME}")

    if ! start_container_with_retry "${CONTAINER_NAME}" 3306 "${MYSQL_IMAGE}" \
        -e MYSQL_ROOT_PASSWORD=root \
        -e MYSQL_DATABASE=secrets \
        -e MYSQL_USER=secrets \
        -e MYSQL_PASSWORD=secrets; then
        err "Failed to start MySQL container ${CONTAINER_NAME}."
        stop_container "${CONTAINER_NAME}"
        return 1
    fi

    if ! wait_for_container_cmd "${CONTAINER_NAME}" 90 "MySQL" \
        sh -c 'mysqladmin ping -h 127.0.0.1 -uroot -proot >/dev/null && mysql -usecrets -psecrets secrets -e "SELECT 1" >/dev/null'; then
        "${CONTAINER_CMD}" logs --tail 50 "${CONTAINER_NAME}" >&2 || true
        stop_container "${CONTAINER_NAME}"
        return 1
    fi

    JDBC_URL="jdbc:mysql://localhost:${CONTAINER_PORT}/secrets"
}

prepare_mssql() {
    DB_KIND="mssql"
    DB_USER="sa"
    DB_PASS='Str0ng!Passw0rd'

    if is_ci; then
        err "MSSQL always starts its own container; run with CI=false."
        return 1
    fi

    if ! detect_container_cmd; then
        err "MSSQL needs Docker or Podman."
        err "Install/start Docker or Podman, set CONTAINER_CMD, or run DBS=h2 ./scripts/test-all-dbs.sh."
        return 1
    fi

    CONTAINER_NAME="kvdb-mssql-$$"
    CONTAINERS+=("${CONTAINER_NAME}")

    if ! start_container_with_retry "${CONTAINER_NAME}" 1433 "${MSSQL_IMAGE}" \
        -e ACCEPT_EULA=Y \
        -e MSSQL_PID=Developer \
        -e MSSQL_SA_PASSWORD='Str0ng!Passw0rd'; then
        err "Failed to start MSSQL container ${CONTAINER_NAME}."
        stop_container "${CONTAINER_NAME}"
        return 1
    fi

    if ! wait_for_container_cmd "${CONTAINER_NAME}" 120 "MSSQL" \
        sh -c 'SQLCMD=/opt/mssql-tools18/bin/sqlcmd; [ -x "$SQLCMD" ] || SQLCMD=sqlcmd; "$SQLCMD" -S localhost -U sa -P "Str0ng!Passw0rd" -C -Q "SELECT 1" >/dev/null'; then
        "${CONTAINER_CMD}" logs --tail 50 "${CONTAINER_NAME}" >&2 || true
        stop_container "${CONTAINER_NAME}"
        return 1
    fi

    log "Creating 'secrets' database if absent..."
    if ! "${CONTAINER_CMD}" exec "${CONTAINER_NAME}" sh -c \
        'SQLCMD=/opt/mssql-tools18/bin/sqlcmd; [ -x "$SQLCMD" ] || SQLCMD=sqlcmd; "$SQLCMD" -S localhost -U sa -P "Str0ng!Passw0rd" -C -Q "IF DB_ID('\''secrets'\'') IS NULL CREATE DATABASE secrets;"' >/dev/null; then
        err "Failed to create the 'secrets' database in MSSQL container ${CONTAINER_NAME}."
        "${CONTAINER_CMD}" logs --tail 50 "${CONTAINER_NAME}" >&2 || true
        stop_container "${CONTAINER_NAME}"
        return 1
    fi

    JDBC_URL="jdbc:sqlserver://localhost:${CONTAINER_PORT};databaseName=secrets;encrypt=false;trustServerCertificate=true"
}

prepare_oracle() {
    DB_KIND="oracle"
    DB_USER="secrets"
    DB_PASS="secrets"

    if is_ci; then
        err "Oracle always starts its own container; run with CI=false."
        return 1
    fi

    if ! detect_container_cmd; then
        err "Oracle needs Docker or Podman."
        err "Install/start Docker or Podman, set CONTAINER_CMD, or run DBS=h2 ./scripts/test-all-dbs.sh."
        return 1
    fi

    CONTAINER_NAME="kvdb-oracle-$$"
    CONTAINERS+=("${CONTAINER_NAME}")

    if ! start_container_with_retry "${CONTAINER_NAME}" 1521 "${ORACLE_IMAGE}" \
        -e ORACLE_PASSWORD=secrets \
        -e APP_USER=secrets \
        -e APP_USER_PASSWORD=secrets; then
        err "Failed to start Oracle container ${CONTAINER_NAME}."
        stop_container "${CONTAINER_NAME}"
        return 1
    fi

    if ! wait_for_container_cmd "${CONTAINER_NAME}" 300 "Oracle" \
        sh -c 'healthcheck.sh >/dev/null 2>&1 || echo "SELECT 1 FROM DUAL;" | sqlplus -s secrets/secrets@FREEPDB1 >/dev/null'; then
        "${CONTAINER_CMD}" logs --tail 50 "${CONTAINER_NAME}" >&2 || true
        stop_container "${CONTAINER_NAME}"
        return 1
    fi

    JDBC_URL="jdbc:oracle:thin:@localhost:${CONTAINER_PORT}/FREEPDB1"
}

record_result() {
    local db="$1" result="$2"
    RESULTS["${db}"]="${result}"
    DB_ORDER+=("${db}")
}

run_lib_suite() {
    local -a mvn
    read -r -a mvn <<< "${MVN_CMD}"
    log ""
    log "Suite: lib (library JPA tests)"
    printf 'Command    :'
    printf ' %q' "${mvn[@]}" -B ${CLEAN} -f "${ROOT}/lib/pom.xml" test \
        -Dkvdb.test.db-kind="${DB_KIND}" \
        -Dkvdb.test.jdbc.url="${JDBC_URL}" \
        -Dkvdb.test.username="${DB_USER}" \
        -Dkvdb.test.password="${DB_PASS}"
    printf '\n'
    "${mvn[@]}" -B ${CLEAN} -f "${ROOT}/lib/pom.xml" test \
        -Dkvdb.test.db-kind="${DB_KIND}" \
        -Dkvdb.test.jdbc.url="${JDBC_URL}" \
        -Dkvdb.test.username="${DB_USER}" \
        -Dkvdb.test.password="${DB_PASS}"
}

run_rest_suite() {
    local -a mvn
    read -r -a mvn <<< "${MVN_CMD}"
    log ""
    log "Suite: rest (REST example)"
    printf 'Command    :'
    printf ' %q' "${mvn[@]}" -B ${CLEAN} test \
        -Dquarkus.datasource.devservices.enabled=false \
        -Dquarkus.datasource.db-kind="${DB_KIND}" \
        -Dquarkus.datasource.jdbc.url="${JDBC_URL}" \
        -Dquarkus.datasource.username="${DB_USER}" \
        -Dquarkus.datasource.password="${DB_PASS}" \
        -Dquarkus.hibernate-orm.database.generation=none
    printf '\n'
    (
        cd "${REST_MODULE}" &&
        "${mvn[@]}" -B ${CLEAN} test \
            -Dquarkus.datasource.devservices.enabled=false \
            -Dquarkus.datasource.db-kind="${DB_KIND}" \
            -Dquarkus.datasource.jdbc.url="${JDBC_URL}" \
            -Dquarkus.datasource.username="${DB_USER}" \
            -Dquarkus.datasource.password="${DB_PASS}" \
            -Dquarkus.hibernate-orm.database.generation=none
    )
}

run_db() {
    local db="$1"
    local status=0
    local -a mvn
    local -a suites
    local suite

    set_db_defaults
    log ""
    log "=================================================================="
    log "Database: ${db}"
    log "=================================================================="

    case "${db}" in
        h2)
            prepare_h2
            ;;
        postgres|postgresql)
            if ! prepare_postgres; then
                record_result "${db}" "FAIL"
                return 0
            fi
            ;;
        mariadb)
            if ! prepare_mariadb; then
                record_result "${db}" "FAIL"
                return 0
            fi
            ;;
        mysql)
            if ! prepare_mysql; then
                record_result "${db}" "FAIL"
                return 0
            fi
            ;;
        mssql)
            if ! prepare_mssql; then
                record_result "${db}" "FAIL"
                return 0
            fi
            ;;
        oracle)
            if ! prepare_oracle; then
                record_result "${db}" "FAIL"
                return 0
            fi
            ;;
        *)
            err "Unsupported database '${db}'. Use h2, postgres, postgresql, mariadb, mysql, mssql, oracle."
            record_result "${db}" "FAIL"
            return 0
            ;;
    esac

    read -r -a mvn <<< "${MVN_CMD}"
    if [[ ${#mvn[@]} -eq 0 ]]; then
        err "MVN_CMD is empty."
        record_result "${db}" "FAIL"
        return 0
    fi

    log "DB kind    : ${DB_KIND}"
    log "JDBC URL   : ${JDBC_URL}"
    log "Username   : ${DB_USER}"
    log "Password   : ${DB_PASS} (test-only credentials)"
    log "Suite      : ${SUITE}"

    # Prepare the database once, then run every requested suite against the
    # same container/service before stopping it. `both` runs REST then lib.
    case "${SUITE}" in
        rest) suites=(rest) ;;
        lib) suites=(lib) ;;
        both) suites=(rest lib) ;;
    esac

    for suite in "${suites[@]}"; do
        case "${suite}" in
            rest)
                if ! run_rest_suite; then
                    status=1
                fi
                ;;
            lib)
                if ! run_lib_suite; then
                    status=1
                fi
                ;;
        esac
        stage_reports "${db}" "${suite}"
    done

    stop_container "${CONTAINER_NAME}"

    if [[ "${status}" -eq 0 ]]; then
        log "Result for ${db}: PASS"
        record_result "${db}" "PASS"
    else
        err "Result for ${db}: FAIL"
        record_result "${db}" "FAIL"
    fi
    return 0
}

# ---------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------

log "Repository : ${ROOT}"
log "Maven      : ${MVN_CMD}"
log "Databases  : ${DBS}"
log "Suite      : ${SUITE}"
log "CI         : ${CI}"

for db in ${DBS}; do
    run_db "${db}"
done

# Republish all per-database reports after the final `mvn clean`.
publish_reports

rc=0
log ""
log "=================================================================="
log "Summary"
log "=================================================================="
if [[ ${#DB_ORDER[@]} -eq 0 ]]; then
    err "No database selected (DBS='${DBS}')."
    exit 1
fi
for db in "${DB_ORDER[@]}"; do
    printf '%-10s %s\n' "${db}" "${RESULTS[${db}]}"
    [[ "${RESULTS[${db}]}" == "PASS" ]] || rc=1
done

if [[ "${rc}" -eq 0 ]]; then
    log "All selected databases passed."
else
    log "At least one database failed."
fi
exit "${rc}"
