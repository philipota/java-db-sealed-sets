# Limits, non-goals and roadmap

This file separates two scopes. The reusable library (`lib/key-vault-db-core`, `lib/key-vault-db-jpa`, `lib/key-vault-db-quarkus`) targets production use; its remaining hardening items are tracked in [docs/LIBRARY_ROADMAP.md](docs/LIBRARY_ROADMAP.md). The `examples/*` modules are deliberately skeletal POC demonstrations of integration; their missing platform features are non-goals, not library defects.

## Status and scope

The reusable library — `key-vault-db-core`, `key-vault-db-jpa` and `key-vault-db-quarkus` — targets production use. It is not claimed to be complete: atomic rotation, documented input limits and typed error codes, and paged listing now exist but are still being hardened; safe and optional schema bootstrap, key lifecycle, packaging and the production test suite remain open, while naming/schema correctness is being hardened. These items are tracked in [docs/LIBRARY_ROADMAP.md](docs/LIBRARY_ROADMAP.md).

The `examples/*` modules are POC skeletons. They demonstrate how to wire the library into a Quarkus application, but they are not production applications and are not a reference architecture for authentication, operations or scale. Their missing platform features are listed below as intentional non-goals.

## Library — constraints and planned hardening

Each item states whether it is a **planned fix** tracked in the roadmap or an **accepted constraint**.

### Key management

- **No envelope encryption / no per-set DEK — accepted constraint.** One master-key version encrypts set payloads. Compromise of that key exposes every ciphertext encrypted with it; rotation rewrites rows. Per-set DEKs wrapped by a KEK/KMS are out of scope for the library and belong to the consuming application (see the roadmap's out-of-scope section).
- **No KMS/HSM adapter is shipped — accepted constraint.** The Quarkus extension loads keys from files through `FileKeyProvider`; there is no cloud KMS, HSM or Vault adapter. Supplying one, and protecting the root of trust, is the consuming application's responsibility.
- **Only one previous key version is supported — accepted constraint.** `KeyProvider.keyFor(version)` resolves `currentVersion` and `currentVersion - 1` only. Rotation must finish before the previous key is retired; skipping versions or keeping a key ring is unsupported.
- **No hot JWT signing-key rotation — accepted constraint.** JWT handling lives only in the REST example; the library has no JWT component. In the example, replacing ML-DSA-65 keys requires a controlled rollout and token re-issuance rather than a hot key-rollover protocol.
- **Rotation is atomic, but real multi-instance concurrency is not yet proven — in progress ([roadmap item 1](docs/LIBRARY_ROADMAP.md#1-atomic-concurrency-safe-rotation-blocker)).** The library exposes `rotateSet(ownerId, setId)` and `rotateOwnerSets(ownerId)`: each locks the row, decrypts with the stored key version, re-encrypts with the current key and updates `key_version` in one library-level transaction, while `countSetsNeedingRotation(ownerId)` reports outstanding work. The REST example now calls `rotateSet` per set. Remaining: concurrency tests on H2 and at least one real database, and documented `CONFLICT`/retry behaviour for competing writers.
- **Key fingerprints are bound per row, but full key lifecycle is not — in progress ([roadmap item 6](docs/LIBRARY_ROADMAP.md#6-key-identity-and-lifecycle-high)).** `KeyProvider.fingerprint(version)` returns a non-secret full SHA-256 of the key bytes, `FileKeyProvider` logs each configured version's fingerprint at startup without logging the key, identical current/previous key material is rejected with `VALIDATION`, and every write/rotation stores the key fingerprint in the row. Read and rotation compare a stored fingerprint with the configured key for that version and fail with `KEY_MISMATCH` on a difference; a null fingerprint (older row or provider without identity) skips the check. Remaining: a fuller key lifecycle/retirement model and KMS/key-id integration, which stay out of scope for the library.

### Migrations and schema

- **Schema management runs before Hibernate; separate migration credentials remain open — in progress ([roadmap item 2](docs/LIBRARY_ROADMAP.md#2-safe-and-optional-schema-bootstrap-high)).** `quarkus.key-vault-db.schema-management` accepts `none`, `validate` (default) and `migrate`. `none` performs no DDL, `validate` fails with `SCHEMA` when the changelog has unrun change sets, and `migrate` applies the changelog with a configurable Liquibase lock wait (`migration-lock-wait-seconds`) and transient-failure retries (`migration-attempts`). A runtime-init recorder runs the migration/validation before Hibernate ORM starts and publishes `JdbcDataSourceSchemaReadyBuildItem` to enforce that order, so `quarkus.hibernate-orm.database.generation=validate` works against a fresh database; the sample, Kotlin sample and REST example tests run in `validate` mode. Remaining: a separate migration datasource/credentials, schema pre-existence/preflight handling, and real-database lock/stale-lock coverage.
- **DDL privileges depend on the schema-management mode — in progress ([roadmap item 2](docs/LIBRARY_ROADMAP.md#2-safe-and-optional-schema-bootstrap-high)).** Only `migrate` applies the key-vault changelog (and therefore its DDL) on the runtime connection. `none` does nothing; `validate` only checks status, though Liquibase may create its bookkeeping changelog/lock tables. Separating migration credentials so the runtime user never needs DDL rights is still open.
- **Baseline / `changelogSync` may be required for existing databases — accepted constraint.** The library uses Liquibase with `keyvaultdb_changelog` for the default `kv_secret_sets` table (custom prefixes/schemas get a derived `keyvaultdb_<hash>_chglog` table). Databases created before this layout need a deliberate `changelogSync`/baseline procedure.
- **Physical naming is composed, with two remaining constraints — in progress ([roadmap item 3](docs/LIBRARY_ROADMAP.md#3-naming-configuration-and-schema-correctness-high)).** `KeyVaultNamingStrategy` now delegates every non-key-vault name to the application strategy configured with `quarkus.hibernate-orm.physical-naming-strategy` (falling back to the `hibernate.physical_naming_strategy` system property and then Hibernate's standard implementation), so an application keeps its own physical naming for its entities. The key-vault table maps to `<table-prefix>secret_sets` and the configured schema is applied as a real schema identifier through `toPhysicalSchemaName`, not folded into the table name. `table-prefix` and `schema` are build-time-fixed, so the migrator and Hibernate target the same physical table. Remaining: a strategy configured only in `persistence.xml` is not visible to the resolver and must instead be set via `quarkus.hibernate-orm.physical-naming-strategy`; the configured schema is still created externally, because the library never creates it.
- **Identifiers are capped at 30 characters — accepted constraint.** Every table, column, index and constraint name the project creates is capped at 30 characters for portability across all supported databases. A prefix or schema that would exceed the limit is rejected at startup.
- **No foreign keys and no per-version table — accepted constraint.** A secret set references an owner UUID, but the schema declares no foreign key to an application `owners` table. There is no per-key-version table: one row per set is re-encrypted in place during rotation, so referential integrity and historical ciphertext retention are application-level concerns.

### Data, API and residual risk

- **Paged listing exists, but the unbounded overload remains — in progress ([roadmap item 5](docs/LIBRARY_ROADMAP.md#5-bounded-listing-and-metadata-queries-high)).** `listSets(ownerId, offset, limit)` returns one page of metadata without loading `encrypted_blob`, `countSets` and `countSetsNeedingRotation` compute counts in SQL, and the Liquibase changelog adds an `(owner_id, created_at)` index. The legacy `listSets(ownerId)` overload is still unbounded and still supported for callers that need every set. Remaining: query-plan and page-boundary coverage on real databases.
- **Input limits and typed error codes exist, with widening coverage — in progress ([roadmap item 4](docs/LIBRARY_ROADMAP.md#4-input-limits-and-error-taxonomy-high)).** The documented limits in `KeyVaultLimits` (name, key, value, entry count, encoded plaintext and page size) are enforced with `VALIDATION` before encryption or a database round trip, and domain, persistence and optimistic-lock failures are wrapped in `KeyVaultDbException` with `code()` returning `NOT_FOUND_OR_DENIED`, `KEY_VERSION_UNSUPPORTED`, `UNREADABLE`, `VALIDATION`, `CONFLICT`, `TRANSIENT` or `INTERNAL`. Messages stay generic and never contain key material, file paths or SQL. Remaining: per-code contract tests and real-database coverage beyond the current suite.
- **Residual replay risk — accepted constraint.** AES-256-GCM with AAD v2 authenticates the encrypted value blob and binds it to the row's owner, set, name and key version; a per-row key fingerprint also detects a key substituted under the same version (`KEY_MISMATCH`). A complete, internally consistent older row (ciphertext plus matching metadata and fingerprint) can still be replayed for the same owner/set while the previous key is still configured. Mitigation is operational: restrict database write access, complete rotation, and retire the previous key promptly. See [docs/THREAT_MODEL.md](docs/THREAT_MODEL.md#residual-risk-ciphertext-replay).

### Packaging and release

- **Not yet a shippable release artifact — planned fix ([roadmap item 7](docs/LIBRARY_ROADMAP.md#7-shippable-artifact-highmedium)).** The version is `1.0.0-SNAPSHOT`. There are no sources/javadoc jars, no `Automatic-Module-Name`, no flatten/published parent POMs, no reproducible-build metadata, no dependency-convergence enforcement, no bounded Quarkus version range, and no formal native-image decision in the build. JVM use is the only tested mode.

## Examples (POC skeletons) — non-goals

These are intentional non-goals of a demonstration skeleton, not defects of the library.

- **The REST example is a reference, not a platform.** It demonstrates JWT auth, audit, rotation, admin routes and metrics, but it is not an IAM/product with user management, a tenancy model beyond owner UUIDs, or a managed key service.
- **Admin tokens are minted out of band.** The service verifies ML-DSA-65 JWTs; admin tokens are produced externally (for example with `scripts/MintPqToken.java` / `PqTokenMinter`) using the private key. There is no admin login or issuance flow.
- **No OIDC / JWKS / federated identity.** Tokens are verified locally with configured ML-DSA-65 key material. There is no OIDC discovery, JWKS endpoint, or federated login.
- **Refresh tokens are not device/IP bound.** Refresh-token rotation and reuse detection exist, but tokens are not bound to a device fingerprint or client IP.
- **No owner lifecycle API.** Owners can be created/listed and owner tokens can be issued/rotated, but there is no audited owner deletion or retention lifecycle API.
- **In-memory pagination.** The REST example filters, sorts and pages by loading the owner's sets through `listSets` and slicing in memory. This is adequate for a demo, not a scale design.
- **DB-backed, fail-open rate limiting.** Rate limiting uses a database fixed window and fails open on database outage. It is not a WAF or edge anti-DDoS layer.
- **No WAF / IDS / TDE.** Network protections and disk/database-level encryption are deployment responsibilities and are not implemented here.
- **Audit purge is destructive, with no SIEM/WORM.** Purge deletes rows (and records a purge event). There is no WORM storage, signed export, or SIEM streaming.
- **No audit-failure metric/alert.** Audit failures are handled as errors but are not exposed as a dedicated metric or alerting signal.

## Testing / assurance

Current workspace test counts: REST 141, core 7, JPA 38, runtime 6, sample Java 14, sample Kotlin 14. These are behavioural tests, not a formal proof of correctness. The production-readiness gaps above include test-coverage gaps; the required suite is listed in [roadmap item 8](docs/LIBRARY_ROADMAP.md#8-production-test-suite-high).

Some databases depend on environment/licence availability. Local validation as documented covers H2/PostgreSQL/MariaDB/MySQL for the library path; MSSQL and Oracle require the appropriate runtime/licence setup. CI coverage is split as described in [docs/TESTING.md](docs/TESTING.md).

## Documentation / process

- Documentation must stay aligned with code. The core/JPA/Quarkus split, JPA/Liquibase schema and ML-DSA-65-only JWT are architectural changes; any future code change must update README/docs in the same change.
- [docs/LIBRARY_ROADMAP.md](docs/LIBRARY_ROADMAP.md) is the single source for the library's production-readiness work. This file records constraints and example non-goals; it is not a second roadmap.
- No formal compliance claim: the project uses FIPS 204 ML-DSA-65 signatures and AES-256-GCM, but this repository alone is not a compliance certification (no audited FIPS module boundary, no SOC/ISO certification artifact).
