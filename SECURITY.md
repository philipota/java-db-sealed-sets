# Security and key-rotation runbook

This document explains how secrets are protected and what to do when a key must be rotated. It describes the code as it exists in this repository. Start with the [README](README.md) if you are new here.

## Reporting a vulnerability

- Do **not** open a public issue for a security flaw.
- Use GitHub **Security Advisories** (*Security -> Report a vulnerability*) or contact the maintainers privately.
- Include the commit/version, reproduction steps, estimated impact, and a proof of concept if you have one. Never include real keys, tokens or customer data in a report.
- The maintainers aim to acknowledge a report within 72 hours and to publish a fix together with an advisory. There is no bounty programme.

## What protects the data

| Control | Implementation in this repository |
|---|---|
| Encryption at rest | Google Tink `Aead` (AES-256-GCM), 32-byte master key. |
| Binding | AAD covers owner, set id, name and key version, and a per-row key fingerprint identifies the key material used; a ciphertext cannot be decrypted for another owner/set, under a different name or version, or with a different key configured under the same version (`KEY_MISMATCH`). |
| Authentication | JWT signed with **ML-DSA-65 only** (FIPS 204, Bouncy Castle 1.79). Header `{"alg":"ML-DSA-65","typ":"JWT"}`. The service verifies the signature, `iss`, `aud`, `sub` (UUID), `exp`, optional `nbf`, the `jti` denylist, and the owner `tv`; `iat` is used for the admin cutoff. |
| Authorisation | `AuthFilter` fails closed on `/api/*` (except the public `/api/auth/refresh` exchange); owner routes require `sub == {ownerId}` unless the caller has `admin`. Admin routes require `admin`. |
| Audit | Sensitive actions write audit rows; audit insert failures are treated as failures (fail-closed behaviour for audited operations). |
| Token handling | Owner access tokens and opaque refresh tokens are returned in the response body when issued; they are not intended to be logged. Refresh tokens are stored as digests and rotated on use. Revocation supports per-token `jti` denylist and admin cutoff / owner token-version bumps. |
| HTTP safety headers | Security headers are applied on API responses (nosniff, deny framing, restrictive CSP, no-store, etc.). |
| Rate limiting | DB-backed fixed-window limit on `/api/*` (configurable). Returns `429` with `Retry-After`; designed to fail open if the DB is unavailable. |

Key material is never logged. When a key cannot be loaded, the service fails with a generic message (for example `Master key unavailable`).

## Master key (Key Vault data encryption)

The library encrypts secret-set payloads with Tink AES-256-GCM.

Configuration (Quarkus extension / REST example):

```properties
quarkus.key-vault-db.master-key-path=/secrets/master-key-v2.bin
quarkus.key-vault-db.previous-key-path=/secrets/master-key-v1.bin  # optional, only during rotation
quarkus.key-vault-db.current-version=2
```

Rules:

- The key file must contain exactly 32 raw bytes, or base64 text that decodes to 32 bytes.
- A missing, unreadable or wrongly sized key fails startup.
- The current key is used for writes. The previous key (when configured) is only for reading rows still encrypted with `currentVersion - 1`.
- `keyFor(version)` resolves only the current version and the immediately previous version.

### Normal / rotation states

- **Normal operation:** one key is enough (`master-key-v2.bin`).
- **During rotation:** mount both current and previous keys; new/updated rows use the current version, old rows can still be read.
- **After rotation:** once no rows need the previous version, remove the previous key and redeploy.

## Master-key rotation (planned)

1. Generate a new 32-byte key outside the cluster.
2. Deploy both keys (old as previous, new as current) and bump `quarkus.key-vault-db.current-version`.
3. Run rotation (per owner first, then global admin rotation) using the REST example endpoints.
4. Verify `needsRotation == 0` for all owners and spot-check reads.
5. Remove the previous key and redeploy.
6. Destroy the old key everywhere (including backups/CI copies) according to your operational policy.

Rotation is sensitive: removing the previous key before all rows are re-encrypted makes old ciphertext unreadable.

## Master-key emergency (compromise)

1. Generate a fresh key immediately.
2. Deploy the fresh key as **current** and keep the compromised key as **previous** temporarily (so existing rows remain decryptable).
3. Bump `current-version` and redeploy.
4. Rotate all sets and confirm no rows still require the old version.
5. Remove the compromised previous key, redeploy, and destroy/revoke it everywhere.
6. Investigate audit logs and preserve evidence before destructive cleanup.

## JWT keys (ML-DSA-65)

The REST example loads an ML-DSA-65 key pair: it verifies incoming tokens with the public key and signs owner tokens with the corresponding private key. Admin tokens are typically minted out of band.

Important points:

- **Algorithm is ML-DSA-65 only.** Do not configure RSA/EC JWT verification.
- The running REST example needs **both** key files: the private key (PKCS#8) to sign owner tokens and the public key (X.509) to verify tokens. Keep the private key secret (mounted file / secret manager).
- Dev/test keys must never be reused in production.
- There is **no hot key-rotation mechanism** for PQ JWT keys in the running service; key replacement requires a controlled rollout and token re-issuance.

### Token issuance and revocation

- Owner access tokens default to a 3600 s TTL; refresh tokens default to 30 days.
- Owner tokens are issued by admin routes (for example create owner / re-issue token / rotate owner token version).
- `POST /api/admin/owners/{ownerId}/token/rotate` bumps the owner token version and invalidates older owner tokens.
- `POST /api/admin/tokens/revoke` adds a `jti` to the denylist (TTL-based).
- `POST /api/admin/tokens/revoke-all` sets a global admin cutoff.
- `POST /api/auth/refresh` rotates refresh tokens; reuse is treated as compromise (family revocation / owner version bump / audit event).

## Audit

The REST example records sensitive actions (set CRUD, rotation, admin actions, auth failures/forbidden/rate-limit events, purge events). Audit is stored in the application database.

- Retention purge is available as an admin operation and can be scheduled by configuration.
- Purge is destructive; there is no WORM/signed export built in.
- Preserve exports before purge if you need forensic retention.

## Operational checklist

- [ ] Secrets mounted read-only, non-root runtime, least privilege.
- [ ] `quarkus.key-vault-db.current-version` matches the mounted current key.
- [ ] Current and previous master keys are different.
- [ ] No previous-key removal before rotation is complete.
- [ ] No keys/tokens in Git, images, logs or tickets.
- [ ] ML-DSA-65 private key protected; admin tokens minted out of band.
- [ ] Owner token rotation/revocation procedure tested.
- [ ] Rate-limit settings reviewed (`secrets.rate-limit.*`), proxy trust configured correctly.
- [ ] Audit retention and purge procedure documented for the deployment.

See also: [LIMITES.md](LIMITES.md) and [docs/THREAT_MODEL.md](docs/THREAT_MODEL.md).
