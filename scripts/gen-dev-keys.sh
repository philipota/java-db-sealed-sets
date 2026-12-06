#!/usr/bin/env bash
# Generate the production-style key material used by the podman/k8s setup.
# Only post-quantum (ML-DSA-65) JWT keys and 32-byte Tink master keys are
# created; there is no RSA key anywhere. Keys are created ONLY in secrets/
# (never in src/main/resources), and ONLY if missing. Never commit these keys
# and never use these dev keys in a real production deployment.
set -euo pipefail
umask 077

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SECRETS_DIR="${ROOT}/secrets"
PQ_PRIVATE_KEY="${SECRETS_DIR}/pq-private-key.bin"
PQ_PUBLIC_KEY="${SECRETS_DIR}/pq-public-key.bin"
MASTER_KEY_V1="${SECRETS_DIR}/master-key-v1.bin"
MASTER_KEY_V2="${SECRETS_DIR}/master-key-v2.bin"

mkdir -p "${SECRETS_DIR}"

find_java() {
  if [[ -n "${JAVA_HOME:-}" && -x "${JAVA_HOME}/bin/java" ]]; then
    echo "${JAVA_HOME}/bin/java"
  elif command -v java >/dev/null 2>&1; then
    command -v java
  else
    return 1
  fi
}

find_bcprov() {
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

generate_pq_keys() {
  if [[ -s "${PQ_PRIVATE_KEY}" && -s "${PQ_PUBLIC_KEY}" ]]; then
    return 0
  fi
  if [[ -e "${PQ_PRIVATE_KEY}" || -e "${PQ_PUBLIC_KEY}" ]]; then
    echo "ERROR: PQ key files exist but are incomplete (need both ${PQ_PRIVATE_KEY} and ${PQ_PUBLIC_KEY})." >&2
    echo "       Remove the partial files manually or regenerate with --force using scripts/GeneratePqKeys.java." >&2
    exit 1
  fi

  local java_bin bcprov_jar
  java_bin="$(find_java)" || {
    echo "ERROR: Java not found (set JAVA_HOME or install java). Cannot generate required ML-DSA-65 PQ keys." >&2
    exit 1
  }
  bcprov_jar="$(find_bcprov)"
  if [[ -z "${bcprov_jar}" || ! -f "${bcprov_jar}" ]]; then
    echo "ERROR: BouncyCastle bcprov jar not found. Set BCPROV_JAR or build the project so target/quarkus-app/lib contains it." >&2
    echo "       Cannot generate required ML-DSA-65 PQ keys (no fake keys will be created)." >&2
    exit 1
  fi

  echo "Generating ML-DSA-65 PQ keys in ${SECRETS_DIR}..."
  "${java_bin}" -cp "${bcprov_jar}" "${ROOT}/scripts/GeneratePqKeys.java" "${SECRETS_DIR}"
  chmod 600 "${PQ_PRIVATE_KEY}" "${PQ_PUBLIC_KEY}"
}

generate_master_key() {
  local path="$1"
  if [[ ! -s "${path}" ]]; then
    head -c 32 /dev/urandom > "${path}"
  fi
  chmod 600 "${path}"
}

generate_pq_keys
generate_master_key "${MASTER_KEY_V1}"
generate_master_key "${MASTER_KEY_V2}"

# Optional test-only master keys: when this script is invoked directly it also
# prepares target/test-classes (the same files the Maven antrun step generates
# at process-test-resources). No signing key is needed by tests: they use an
# in-memory ML-DSA-65 key pair (PqTestKeyMaterial). Never write key material to
# target/classes or the application jar.
TEST_DIR="${ROOT}/examples/key-vault-db-rest/target/test-classes"
mkdir -p "${TEST_DIR}"
for key in dev-master-key.b64 dev-master-key-previous.b64; do
  if [[ ! -s "${TEST_DIR}/${key}" ]]; then
    head -c 32 /dev/urandom | base64 | tr -d '\n' > "${TEST_DIR}/${key}"
  fi
  chmod 600 "${TEST_DIR}/${key}"
done

echo "PQ keys (ML-DSA-65, generated only if missing):"
echo "  private: ${PQ_PRIVATE_KEY}"
echo "  public:  ${PQ_PUBLIC_KEY}"
echo "Master keys (generated only if missing):"
echo "  previous (v1): ${MASTER_KEY_V1}"
echo "  current  (v2): ${MASTER_KEY_V2}"
echo "Test master keys (generated only if missing): ${TEST_DIR}"
echo "No key material is written to src/ or to the application jar."
echo "These are DEV-ONLY keys. Do not commit or use in production."
