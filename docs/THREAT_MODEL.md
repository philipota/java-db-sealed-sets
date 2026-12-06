---
title: "Threat model"
---

# Threat model

This document summarises the threats considered by java-db-sealed-sets and the
mitigations implemented in the code. It describes the code as it exists in the
repository.

## Assets

- Secret sets stored encrypted in the database (confidentiality and integrity).
- Master encryption keys (AES-256, via Google Tink).
- JWT signing/verifying keys (ML-DSA-65, FIPS 204, post-quantum).
- Owner and admin bearer tokens, including refresh tokens.
- Audit log integrity.

## Trust boundaries

- Clients are untrusted; every `/api/*` request is authenticated and authorised, except the public `POST /api/auth/refresh` token exchange.
- The database is trusted for availability but not for confidentiality: ciphertexts
  are stored there, so a database leak must not reveal plaintext.
- Kubernetes Secrets / mounted volumes are trusted for key material.
- The application process is trusted.

## Threats, mitigations and status

| Threat | Mitigation | Status |
|---|---|---|
| Brute force on tokens | Short-lived access tokens with refresh-token rotation; per-token denylist (`jti`); owner `token_version` bump on rotation; DB-backed rate limiting on `/api/*` (fixed window). | Mitigated |
| Brute force on ciphertext | AES-256-GCM with 256-bit master keys; AAD binding prevents ciphertext reuse/movement. | Mitigated |
| Quantum adversary (Grover on AES) | AES-256 retains ~128 bits of post-quantum security; no change required. | Accepted |
| Quantum adversary (Shor on RSA/ECDSA) | JWTs are signed with **ML-DSA-65 only** (FIPS 204, Bouncy Castle). There is no RSA/EC signature path. | Mitigated (design) |
| Token replay / reuse | Refresh-token rotation with atomic consumption; reuse revokes the whole owner family, bumps `token_version` and audits `REFRESH_TOKEN_REUSED`. | Mitigated |
| Token theft (single token) | Per-token `jti` denylist and global admin cutoff (`/api/admin/tokens/...`). | Mitigated |
| Cross-owner data access | `AuthFilter` requires `sub == {ownerId}` unless admin; SQL/JPQL predicates are scoped by `owner_id`; AAD mismatch fails decryption. | Mitigated |
| Data tampering in DB | AES-256-GCM authentication tag; AAD `owner:id`; ciphertext binding. | Mitigated |
| Audit tampering | Audit rows are written in the business transaction (fail-closed); retention purge is auditable (`AUDIT_PURGED`). No WORM/signed export. | Partially mitigated |
| Secret leakage via logs/errors | Generic client messages; stack traces stay in logs with request id; keys and tokens never logged. | Mitigated |
| Rate-limit bypass / DoS | DB-backed fixed window shared across replicas; fail-open on DB outage (availability over strictness). | Partially mitigated |
| Missing audit-failure visibility | No metric or alert for audit insert failures beyond logging. | Open |
| KMS/HSM compromise of root of trust | Out of scope; no shipped adapter. | Out of scope |
| AI-assisted cryptanalysis | LLMs do not accelerate brute force, factor integers or invert AES. Realistic risks are operational. | Not applicable |
| Social engineering / phishing | Out of scope of this service; rely on organisational controls. | Out of scope |
| Prompt injection against LLM tooling | Out of scope; the service embeds no LLM. | Out of scope |

## Brute force

- Short-lived owner tokens with refresh-token rotation.
- Per-token denylist (`jti`) and owner `token_version` bump on rotation.
- DB-backed rate limiting on `/api/*`.
- Strong master keys (256 bits) and AES-256-GCM; no password-based KDF in the hot path.

## Quantum adversaries

- **Grover on AES-256**: Grover's algorithm halves the effective security of a symmetric key, so AES-256 provides ~128 bits of post-quantum security. No change is required.
- **Shor on RSA/ECDSA**: Shor's algorithm breaks RSA and elliptic-curve signatures. This project does **not** use RSA or EC JWT signatures. Tokens are signed and verified with **ML-DSA-65** (FIPS 204) only. Admin tokens are minted out of band with the same ML-DSA-65 key material.

## AI-assisted attacks

- Large language models do not provide a cryptanalytic speed-up: they cannot accelerate brute force, factor large integers, or invert AES. Realistic risks are operational:
  - Secret leakage through prompts, logs or training data. Mitigation: keys and tokens are never logged; error messages are generic.
  - Social engineering and phishing of operators. Mitigation: out of scope of this service; rely on organisational controls.
  - Prompt injection against any LLM-based tooling around the service. Mitigation: out of scope; the service itself does not embed an LLM.

## Out of scope

- Physical attacks on the host.
- Compromise of the root of trust (Kubernetes Secrets, HSM, operator workstation holding PQ keys).
- Denial of service at the network layer.
- Formal cryptographic proof of the full protocol composition.
