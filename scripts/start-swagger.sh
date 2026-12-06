#!/usr/bin/env bash
# One-command local dev server with Swagger UI ready to use.
# Generates (only if missing) dev-only ML-DSA-65 signing keys and Tink master
# keys, mints a short-lived ML-DSA-65 admin JWT, then starts Quarkus with
# in-memory H2. No RSA key is involved anywhere.
# SWAGGER_DRY_RUN=1 prepares everything and prints URLs/token without Java.
set -euo pipefail
umask 077

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export JAVA_HOME="${JAVA_HOME:-/home/arp_usr/.jdks/temurin-20.0.1}"
export PATH="${JAVA_HOME}/bin:${ROOT}:${PATH}"

SECRETS_DIR="${ROOT}/secrets"
PQ_PRIVATE_KEY="${SECRETS_DIR}/pq-private-key.bin"
PQ_PUBLIC_KEY="${SECRETS_DIR}/pq-public-key.bin"
MASTER_KEY_V2="${SECRETS_DIR}/master-key-v2.bin"

OWNER_UUID="11111111-2222-3333-4444-555555555555"
SWAGGER_URL="http://localhost:8080/q/swagger-ui/"
OPENAPI_URL="http://localhost:8080/q/openapi"

find_bcprov_jar() {
  if [[ -n "${BCPROV_JAR:-}" && -f "${BCPROV_JAR}" ]]; then
    echo "${BCPROV_JAR}"
    return 0
  fi
  local m2_candidate="${HOME}/.m2/repository/org/bouncycastle/bcprov-jdk18on/1.79/bcprov-jdk18on-1.79.jar"
  local target_candidate="${ROOT}/examples/key-vault-db-rest/target/quarkus-app/lib/main/org.bouncycastle.bcprov-jdk18on-1.79.jar"
  if [[ -f "${m2_candidate}" ]]; then
    echo "${m2_candidate}"
  elif [[ -f "${target_candidate}" ]]; then
    echo "${target_candidate}"
  else
    find "${ROOT}/examples/key-vault-db-rest/target/quarkus-app/lib" \
      -name 'org.bouncycastle.bcprov-jdk18on-*.jar' -print -quit 2>/dev/null || true
  fi
}

# ML-DSA-65 signing keys + master keys, generated only when absent.
bash "${ROOT}/scripts/gen-dev-keys.sh"

BCPROV_JAR_PATH="$(find_bcprov_jar)"
if [[ -z "${BCPROV_JAR_PATH}" || ! -f "${BCPROV_JAR_PATH}" ]]; then
  echo "ERROR: BouncyCastle bcprov jar not found (set BCPROV_JAR or run mvn package once)." >&2
  exit 1
fi

# The dev profile does not use test-classpath key material: provide the 32-byte
# Tink master key through MASTER_KEY_B64 unless the caller already did so.
if [[ -z "${MASTER_KEY_B64:-}" ]]; then
  export MASTER_KEY_B64="$(base64 -w0 "${MASTER_KEY_V2}")"
fi

# Short-lived ML-DSA-65 admin token for the dev issuer/audience.
gen_admin_token() {
  java -cp "${BCPROV_JAR_PATH}" "${ROOT}/scripts/MintPqToken.java" \
    --pq-private "${PQ_PRIVATE_KEY}" \
    --issuer java-db-sealed-sets-dev \
    --audience java-db-sealed-sets-dev \
    --subject "${OWNER_UUID}" \
    --groups admin \
    --ttl 600
}

ADMIN_TOKEN="$(gen_admin_token)"

echo
echo "=============================================="
echo " Swagger UI (local dev)"
echo "=============================================="
echo " Swagger UI : ${SWAGGER_URL}"
echo " OpenAPI    : ${OPENAPI_URL}"
echo " Owner UUID : ${OWNER_UUID}"
echo " Admin JWT  : ${ADMIN_TOKEN}"
echo " Authorize  : paste the token alone (no 'Bearer ' prefix), 600s lifetime"
echo "=============================================="

if [[ "${SWAGGER_DRY_RUN:-0}" == "1" ]]; then
  echo " SWAGGER_DRY_RUN=1: keys and token generated; Quarkus was NOT started."
  exit 0
fi

cd "${ROOT}/examples/key-vault-db-rest"
exec "${ROOT}/mvnw" quarkus:dev -Dquarkus.swagger-ui.always-include=true \
  -Dquarkus.datasource.db-kind=h2 \
  -Dquarkus.datasource.jdbc.url='jdbc:h2:mem:swagger;DB_CLOSE_DELAY=-1' \
  -Dsecrets.jwt.pq.private-key-path="${PQ_PRIVATE_KEY}" \
  -Dsecrets.jwt.pq.public-key-path="${PQ_PUBLIC_KEY}"
