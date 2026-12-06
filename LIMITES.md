# Known limits and out-of-scope items

This is an honest list of what the project **does not** do or does not guarantee. Each item states the practical impact. This project should not be presented as "100% production-ready".

For implemented behaviour, see [README.md](README.md) and [docs/FULL_DOCUMENTATION.md](docs/FULL_DOCUMENTATION.md).

## Architecture / scope

### The reusable library is an embedded Java API (no REST/auth layer)

`key-vault-db-core/jpa/quarkus` provide an embeddable `KeyVaultDb` API and Quarkus wiring. They do **not** provide HTTP endpoints, authentication, authorisation, or an audit API. The reference REST layer lives in `examples/key-vault-db-rest`.

*To lift:* keep the library transport-agnostic, or publish a separate optional REST/security module with its own threat model.

### REST example is a reference, not a complete platform

The REST example demonstrates JWT auth, audit, rotation, admin routes and metrics, but it is not a full IAM/platform product (no user management UI, no tenancy model beyond owner UUIDs, no managed key service).

## Authentication and identity

### Admin tokens are minted out of band

The service verifies ML-DSA-65 JWTs. Admin tokens are minted outside the service (e.g. `scripts/MintPqToken.java` / `PqTokenMinter`) with the private key. The service does not provide an admin login/issuance flow.

*Impact:* key handling and token distribution are operational responsibilities.

*To lift:* integrate an external identity provider/workflow or a controlled admin issuance process with HSM-backed signing.

### No OIDC / JWKS / federated identity

Tokens are verified locally using configured ML-DSA-65 key material. There is no OIDC discovery, JWKS rotation endpoint, or federated login.

*To lift:* add an identity federation layer while preserving strict claim checks.

### `sub` must be a UUID

The owner identity is the JWT `sub` parsed as a UUID.

*To lift:* change the identity contract deliberately across API, storage and audit.

### No owner deletion / lifecycle API

Owners can be created/listed and owner tokens can be issued/rotated (admin routes), but there is no audited owner deletion/retention lifecycle API.

*To lift:* add audited lifecycle operations with explicit retention rules.

### Refresh tokens are not device/IP bound

Refresh tokens are rotated and reuse is detected, but they are not bound to a device fingerprint or client IP.

*To lift:* add binding/fingerprinting if required by the threat model.

## Cryptography and key management

### No envelope encryption / no per-set DEK

A master key version encrypts set payloads. Compromise of that key exposes ciphertexts encrypted with it; rotation rewrites rows.

*To lift:* introduce per-set DEKs wrapped by a KEK/KMS, with a migration plan.

### No KMS/HSM adapter is shipped

Master keys are loaded from files by `FileKeyProvider` (Quarkus extension). No cloud KMS/HSM adapter is shipped.

*To lift:* provide `KeyProvider` adapters (KMS/HSM/Vault) with envelope encryption and operational docs.

### Previous-key support is only one version back

`KeyProvider.keyFor(version)` resolves only `currentVersion` and `currentVersion - 1`.

*Impact:* rotation must be completed before retiring the previous key; skipping versions is unsupported.

*To lift:* support a key ring with explicit policy.

### No hot rotation for ML-DSA-65 JWT keys

JWT ML-DSA-65 key replacement is not hot-reloaded by a dedicated key-rollover protocol. Replacing keys requires a controlled rollout and token re-issuance.

*To lift:* add versioned verification keys (kid/JWKS-like local set) and planned rollover.

## Database / migrations

### Timestamps are BIGINT Unix epoch microseconds

Storing timestamps as BIGINT Unix epoch microseconds (UTC) eliminates timestamp-type and time-precision differences between databases; the rate-limit window remains in whole seconds.

### Identifiers are capped at 30 characters

Every table, column, index and constraint name the project creates is capped at 30 characters for portability across all supported databases. A configurable table prefix or schema name whose resulting identifier would exceed that limit is rejected at startup with a clear error.

### Liquibase baseline/`changelogSync` required for some historical databases

The library uses Liquibase with the `keyvaultdb_changelog` table for the default `kv_secret_sets` table (custom prefixes/schemas get a derived `keyvaultdb_<hash>_chglog` table); the REST example uses Liquibase's default `DATABASECHANGELOG` table. Existing databases created before the Liquibase layout may need `changelogSync` or a baseline strategy.

*Impact:* first migration on legacy DBs must be handled carefully.

*To lift:* document and test `changelogSync`/baseline procedures per environment.

### Schema/index/constraint portability is bounded by tested dialects

The JPA model and the Liquibase changelog are written for the supported dialects. Exotic vendor behaviours/version differences may still require adjustments.

### No foreign keys or per-version table

Secret sets reference an owner UUID but the schema declares no foreign key to the application `owners` table (the library is also usable without that table). There is no per-key-version table: one row per set is re-encrypted in place during rotation.

*Impact:* referential integrity and historical ciphertext versions are application-level concerns, not database-enforced.

*To lift:* add optional FK/retention models where the consuming application owns the schema.

## API / operations

### In-memory pagination in places

Some list endpoints may load and paginate in memory depending on implementation path.

*Impact:* large datasets can increase memory/latency.

*To lift:* push pagination to the database for all large collections.

### Rate limiting is DB-backed and fail-open

Rate limiting uses a DB fixed window and is designed to fail open on DB outage.

*Impact:* protects basic abuse cases but is not a full WAF/edge anti-DDoS solution.

*To lift:* add edge rate limiting/WAF and stronger distributed policies.

### No WAF / IDS / TDE

Network protections and disk/database-level encryption (TDE) are deployment responsibilities.

### Audit purge is destructive

Audit purge deletes rows (and records a purge event). There is no WORM storage, signed export, or SIEM streaming built in.

*Impact:* operators must export/retain audit data externally if required.

*To lift:* stream to SIEM and/or use append-only signed storage.

### No audit-failure metric/alert

Audit failures are handled as errors but are not exposed as a dedicated metric/alerting signal.

*To lift:* add counters and alert rules.

## Testing / assurance

### Coverage is meaningful but not proof of correctness

Current workspace test counts: REST 139, core 6, JPA 7, sample Java 14, sample Kotlin 14. This is a behavioural safety net, not a formal proof.

### Some DBs depend on environment/licence availability

Local validation in this workspace covers h2/postgresql/mariadb/mysql for the library path as reported; mssql/oracle require the appropriate runtime/licensing setup.

## Documentation / process

### Docs must stay aligned with code

This branch changed architecture substantially (core/jpa/quarkus split, JPA/Liquibase, ML-DSA-65-only JWT). Any future code change must update README/docs in the same change.

### No formal compliance claim

The project uses FIPS 204 ML-DSA-65 signatures and AES-256-GCM, but this repository alone is not a compliance certification (no audited FIPS module boundary, no SOC/ISO certification artifact).
