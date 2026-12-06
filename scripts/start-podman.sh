#!/usr/bin/env bash
# Local podman/k8s-style run. Secrets stay in secrets/ and are never copied into src/.
set -euo pipefail
umask 077

ROOT="$(cd "$(dirname "$0")/.." && pwd)"

# --- NetworkPolicy rendering -------------------------------------------------
# scripts/k8s/networkpolicy.yaml is a template: resolve its CIDRs and namespace
# names from the machine running Podman instead of hardcoding them in the file.
# First IPv4 of a host name (empty when the name cannot be resolved).
lookup_ipv4() {
  getent ahostsv4 "$1" 2>/dev/null | awk 'NR == 1 { print $1 }' || true
}

HOST_IP="$(lookup_ipv4 host.containers.internal)"
if [[ -z "${HOST_IP}" ]]; then
  HOST_IP="$(hostname -I 2>/dev/null | awk '{ print $1 }' || true)"
fi
HOST_IP="${HOST_IP:-127.0.0.1}"

DB_HOST="${DB_HOST:-host.containers.internal}"
DB_HOST_IP="$(lookup_ipv4 "${DB_HOST}")"
if [[ -z "${DB_HOST_IP}" ]]; then
  # Cluster service names are not resolvable from the host: use its gateway.
  echo "warning: cannot resolve DB_HOST='${DB_HOST}'; using ${HOST_IP}" >&2
  DB_HOST_IP="${HOST_IP}"
fi
DB_CIDR="${DB_HOST_IP}/32"
DNS_CIDR="${HOST_IP}/32"
INGRESS_NAMESPACE="${INGRESS_NAMESPACE:-ingress-nginx}"
KUBE_DNS_NAMESPACE="${KUBE_DNS_NAMESPACE:-kube-system}"

render_networkpolicy() {
  sed -e "s|__DB_CIDR__|${DB_CIDR}|g" \
      -e "s|__DNS_CIDR__|${DNS_CIDR}|g" \
      -e "s|__INGRESS_NAMESPACE__|${INGRESS_NAMESPACE}|g" \
      -e "s|__KUBE_DNS_NAMESPACE__|${KUBE_DNS_NAMESPACE}|g" \
      "${ROOT}/scripts/k8s/networkpolicy.yaml"
}

# Inspection mode: render and print the manifest, then exit without Podman.
if [[ "${NETWORKPOLICY_ONLY:-0}" == "1" ]]; then
  NP_MANIFEST="$(mktemp)"
  trap 'rm -f "${NP_MANIFEST}"' EXIT
  chmod 600 "${NP_MANIFEST}"
  render_networkpolicy > "${NP_MANIFEST}"
  echo "Rendered NetworkPolicy (HOST_IP=${HOST_IP}, DB_CIDR=${DB_CIDR}, DNS_CIDR=${DNS_CIDR})" >&2
  cat "${NP_MANIFEST}"
  exit 0
fi

SECRETS_DIR="${ROOT}/secrets"
V1_KEY="${SECRETS_DIR}/master-key-v1.bin"
V2_KEY="${SECRETS_DIR}/master-key-v2.bin"
PQ_PRIVATE_KEY="${SECRETS_DIR}/pq-private-key.bin"
PQ_PUBLIC_KEY="${SECRETS_DIR}/pq-public-key.bin"
DATA_DIR="${ROOT}/data"
HOST_UID="$(id -u)"
HOST_GID="$(id -g)"
IMAGE="${IMAGE:-java-db-sealed-sets:1.0.0}"
mkdir -p "${DATA_DIR}" "${SECRETS_DIR}"
chown "${HOST_UID}:${HOST_GID}" "${DATA_DIR}" 2>/dev/null || true

# Generate the ML-DSA-65 PQ keys and Tink master keys in secrets/ if missing
# (never writes to src/). No RSA key material is created.
bash "${ROOT}/scripts/gen-dev-keys.sh"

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

# Generate a short-lived ML-DSA-65 JWT signed with the PQ private key.
# Usage: gen_token <subject> <groups>
gen_token() {
  local subject="$1" groups="$2"
  if [[ ! -f "${PQ_PRIVATE_KEY}" ]]; then
    echo "(pq private key missing - token not generated)" >&2
    return 1
  fi
  local java_bin bcprov_jar
  java_bin="${JAVA_HOME:+${JAVA_HOME}/bin/java}"
  java_bin="${java_bin:-$(command -v java)}"
  bcprov_jar="$(find_bcprov_jar)"
  if [[ -z "${bcprov_jar}" || ! -f "${bcprov_jar}" ]]; then
    echo "(BouncyCastle jar missing - token not generated; set BCPROV_JAR)" >&2
    return 1
  fi
  "${java_bin}" -cp "${bcprov_jar}" "${ROOT}/scripts/MintPqToken.java" \
    --pq-private "${PQ_PRIVATE_KEY}" \
    --issuer java-db-sealed-sets \
    --audience java-db-sealed-sets \
    --subject "${subject}" \
    --groups "${groups}" \
    --ttl 900
}

# Tear down any previous pod with the same name (best effort).
podman kube down "${ROOT}/scripts/k8s/deployment.yaml" >/dev/null 2>&1 || true

# Master key rotation layout: v1 = previous (decrypt), v2 = current (encrypt).
# Each key is generated independently from 32 bytes of /dev/urandom when absent;
# v2 is NEVER a copy of v1, so the two keys always hold distinct bytes.
if [[ ! -s "${V1_KEY}" ]]; then
  head -c 32 /dev/urandom > "${V1_KEY}"
  chmod 600 "${V1_KEY}"
fi
if [[ ! -s "${V2_KEY}" ]]; then
  head -c 32 /dev/urandom > "${V2_KEY}"
  chmod 600 "${V2_KEY}"
fi

# Base64 of the raw keys for the Kubernetes Secret data fields.
MASTER_KEY_V1_B64="$(base64 -w0 "${V1_KEY}")"
MASTER_KEY_V2_B64="$(base64 -w0 "${V2_KEY}")"

# ML-DSA-65 PQ signing keys (required in prod). Generated in secrets/ by gen-dev-keys.sh.
if [[ ! -s "${PQ_PRIVATE_KEY}" || ! -s "${PQ_PUBLIC_KEY}" ]]; then
  echo "ERROR: PQ signing keys missing in ${SECRETS_DIR} (expected pq-private-key.bin and pq-public-key.bin)." >&2
  echo "       Run scripts/gen-dev-keys.sh or provide the keys before starting." >&2
  exit 1
fi
PQ_PRIVATE_B64="$(base64 -w0 "${PQ_PRIVATE_KEY}")"
PQ_PUBLIC_B64="$(base64 -w0 "${PQ_PUBLIC_KEY}")"

# DB credentials (overridable via env DB_USER/DB_PASS).
DB_USER="${DB_USER:-secrets}"
DB_PASS="${DB_PASS:-secrets}"
DB_USER_B64="$(printf '%s' "${DB_USER}" | base64 -w0)"
DB_PASS_B64="$(printf '%s' "${DB_PASS}" | base64 -w0)"

# DB_HOST was resolved above (default: host.containers.internal). The manifest's
# DB_HOST env defaults to localhost and is overridden in prod via a ConfigMap;
# Podman cannot resolve cluster services, so the local run reaches the DB on the
# host. The same DB_HOST substitutes $(DB_HOST) in the deployment manifest below.

# Build the container image.
echo "Building container image ${IMAGE}..."
podman build -t "${IMAGE}" -f "${ROOT}/Containerfile" "${ROOT}"

# Create a Kubernetes-style Secret manifest, then play it together with the Deployment.
# The manifest holds key material and is deleted on exit; it is never committed.
SECRET_MANIFEST="$(mktemp)"
trap 'rm -f "${SECRET_MANIFEST}"' EXIT
chmod 600 "${SECRET_MANIFEST}"
cat > "${SECRET_MANIFEST}" <<EOF
apiVersion: v1
kind: Secret
metadata:
  name: master-keys
type: Opaque
data:
  master-key-v1.bin: ${MASTER_KEY_V1_B64}
  master-key-v2.bin: ${MASTER_KEY_V2_B64}
  pq-private-key.bin: ${PQ_PRIVATE_B64}
  pq-public-key.bin: ${PQ_PUBLIC_B64}
---
apiVersion: v1
kind: Secret
metadata:
  name: db-credentials
type: Opaque
data:
  username: ${DB_USER_B64}
  password: ${DB_PASS_B64}
# Mounted (if ever) with defaultMode: 0400
---
EOF
# The checked-in manifest uses portable defaults (UID/GID 10001, $(DB_HOST)).
# For the local --userns=keep-id Podman run, substitute the host IDs and a
# resolvable DB host; Kubernetes keeps the manifest defaults/ConfigMap values.
sed -e "s|fsGroup: 10001|fsGroup: ${HOST_GID}|g" \
    -e "s|runAsUser: 10001|runAsUser: ${HOST_UID}|g" \
    -e "s|runAsGroup: 10001|runAsGroup: ${HOST_GID}|g" \
    -e 's|\$(DB_HOST)|'"${DB_HOST}"'|g' \
    "${ROOT}/scripts/k8s/deployment.yaml" >> "${SECRET_MANIFEST}"

# Add the rendered NetworkPolicy as its own document in the same play batch.
printf '%s\n' '---' >> "${SECRET_MANIFEST}"
render_networkpolicy >> "${SECRET_MANIFEST}"

echo "Starting application with podman (Kubernetes syntax)..."
podman kube play --replace --userns=keep-id --publish 8080:8080 "${SECRET_MANIFEST}"

# Never print tokens: write them to an owner-only temp file and print only its path.
TOKENS_FILE="$(mktemp)"
chmod 600 "${TOKENS_FILE}"
SUBJECT="11111111-2222-3333-4444-555555555555"
{
  printf 'ADMIN_TOKEN=%s\n' "$(gen_token "${SUBJECT}" admin)"
  printf 'USER_TOKEN=%s\n' "$(gen_token "${SUBJECT}" user)"
} > "${TOKENS_FILE}"

echo
echo "=============================================="
echo " Application started successfully"
echo "=============================================="
echo " OpenAPI    : http://localhost:8080/q/openapi"
echo " Health     : http://localhost:8080/q/health"
echo " Example owner UUID: ${SUBJECT}"
echo " Tokens (admin/user, mode 600, 900s): ${TOKENS_FILE}"
echo " Add -H \"Authorization: Bearer <token from that file>\" to the curl below."
echo " Create a set:"
echo "   curl -X POST 'http://localhost:8080/api/owners/${SUBJECT}/secret-sets?name=db-prod' \\"
echo "     -H 'Content-Type: application/json' \\"
echo "     -d '{\"secrets\":{\"user\":\"svc_a\",\"password\":\"passA\"}}'"
echo "=============================================="
