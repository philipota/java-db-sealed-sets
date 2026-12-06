# Limits, non-goals and roadmap

This file separates two scopes. The reusable library (`lib/key-vault-db-core`, `lib/key-vault-db-jpa`, `lib/key-vault-db-quarkus`) targets production use; its remaining hardening items are tracked in [docs/LIBRARY_ROADMAP.md](docs/LIBRARY_ROADMAP.md). The `examples/*` modules are deliberately skeletal POC demonstrations of integration; their missing platform features are non-goals, not library defects.

## Status and scope

The reusable library — `key-vault-db-core`, `key-vault-db-jpa` and `key-vault-db-quarkus` — targets production use. It is not claimed to be complete: atomic rotation, safe and optional schema bootstrap, naming/schema correctness, input limits and typed errors, bounded listing, key lifecycle, packaging and the production test suite are still open. These items are tracked in [docs/LIBRARY_ROADMAP.md](docs/LIBRARY_ROADMAP.md).

The `examples/*` modules are POC skeletons. They demonstrate how to wire the library into a Quarkus application, but they are not production applications and are not a reference architecture for authentication, operations or scale. Their missing platform features are listed below as intentional non-goals.

## Library — constraints and planned hardening

Each item states whether it is a **planned fix** tracked in the roadmap or an **accepted constraint**.

### Key management

- **No envelope encryption / no per-set DEK — accepted constraint.** One master-key version encrypts set payloads. Compromise of that key exposes every ciphertext encrypted with it; rotation rewrites rows. Per-set DEKs wrapped by a KEK/KMS are out of scope for the library and belong to the consuming application (see the roadmap's out-of-scope section).
- **No KMS/HSM adapter is shipped — accepted constraint.** The Quarkus extension loads keys from files through `FileKeyProvider`; there is no cloud KMS, HSM or Vault adapter. Supplying one, and protecting the root of trust, is the consuming application's responsibility.
- **Only one previous key version is supported — accepted constraint.** `KeyProvider.keyFor(version)` resolves `currentVersion` and `currentVersion - 1` only. Rotation must finish before the previous key is retired; skipping versions or keeping a key ring is unsupported.
- **No hot JWT signing-key rotation — accepted constraint.** JWT handling lives only in the REST example; the library has no JWT component. In the example, replacing ML-DSA-65 keys requires a controlled rollout and token re-issuance rather than a hot key-rollover protocol.
- **No atomic rotation API — planned fix ([roadmap item 1](docs/LIBRARY_ROADMAP.md#1-atomic-concurrency-safe-rotation-blocker)).** The library exposes no `rotateSet` or `rotateOwnerSets`. The REST example rotates by reading a set and calling `updateSet` per set, so lock, decrypt, re-encrypt and `key_version` update are not one library-level transaction.
- **No key identity or lifecycle metadata — planned fix ([roadmap item 6](docs/LIBRARY_ROADMAP.md#6-key-identity-and-lifecycle-high)).** A key version is only an integer. There is no key id/fingerprint bound to a version, no non-secret fingerprint at startup, and identical current/previous key material is not rejected.

### Migrations and schema

- **Schema bootstrap is unconditional — planned fix ([roadmap item 2](docs/LIBRARY_ROADMAP.md#2-safe-and-optional-schema-bootstrap-high)).** `KeyVaultSchemaBootstrap` applies the Liquibase changelog on every startup through `StartupEvent`, using the runtime datasource. There is no `schema-management=none|validate|migrate` switch, no separate migration datasource/credentials, and no explicit ordering guarantee relative to Hibernate initialization.
- **DDL privileges are required by the runtime datasource — planned fix ([roadmap item 2](docs/LIBRARY_ROADMAP.md#2-safe-and-optional-schema-bootstrap-high)).** Because migration happens on the runtime connection today, that user needs DDL rights. Separating migration credentials and documenting the required privileges is part of the same roadmap item.
- **Baseline / `changelogSync` may be required for existing databases — accepted constraint.** The library uses Liquibase with `keyvaultdb_changelog` for the default `kv_secret_sets` table (custom prefixes/schemas get a derived `keyvaultdb_<hash>_chglog` table). Databases created before this layout need a deliberate `changelogSync`/baseline procedure.
- **Physical naming strategy and schema mapping are not composable — planned fix ([roadmap item 3](docs/LIBRARY_ROADMAP.md#3-naming-configuration-and-schema-correctness-high)).** The extension contributes a global Hibernate `physical_naming_strategy` for the default persistence unit, so an application cannot keep its own physical naming strategy there. The configured schema is currently folded into the table identifier (`schema.table`) rather than expressed as a real schema identifier, and prefix/schema are runtime values read independently by the migrator and Hibernate.
- **Identifiers are capped at 30 characters — accepted constraint.** Every table, column, index and constraint name the project creates is capped at 30 characters for portability across all supported databases. A prefix or schema that would exceed the limit is rejected at startup.
- **No foreign keys and no per-version table — accepted constraint.** A secret set references an owner UUID, but the schema declares no foreign key to an application `owners` table. There is no per-key-version table: one row per set is re-encrypted in place during rotation, so referential integrity and historical ciphertext retention are application-level concerns.

### Data, API and residual risk

- **Listing is unbounded — planned fix ([roadmap item 5](docs/LIBRARY_ROADMAP.md#5-bounded-listing-and-metadata-queries-high)).** `listSets(ownerId)` returns every set for an owner. There is no paged or projection query, and the only index is on `owner_id`, not `(owner_id, created_at)`. A paged API and the supporting index are planned.
- **No library input limits or typed error codes — planned fix ([roadmap item 4](docs/LIBRARY_ROADMAP.md#4-input-limits-and-error-taxonomy-high)).** The library relies on `Objects.requireNonNull` for required arguments and leaves maximum name/key/value/entry/total sizes undocumented. Domain failures use a single `KeyVaultDbException` type with message strings, while null arguments surface as `NullPointerException`; persistence and optimistic-lock failures are not wrapped in stable typed codes.
- **Residual metadata and replay risk — accepted constraint.** AES-256-GCM with AAD `ownerId:setId` authenticates the encrypted value blob and binds it to that owner and set. It does not authenticate the row's `owner_id`, `name` or `key_version` columns, and an older valid ciphertext can be replayed for the same owner/set while the previous key is still configured. Mitigation is operational: restrict database write access, complete rotation, and retire the previous key promptly. See [docs/THREAT_MODEL.md](docs/THREAT_MODEL.md#residual-risk-unauthenticated-metadata-and-ciphertext-replay).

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

Current workspace test counts: REST 139, core 6, JPA 7, sample Java 14, sample Kotlin 14. These are behavioural tests, not a formal proof of correctness. The production-readiness gaps above include test-coverage gaps; the required suite is listed in [roadmap item 8](docs/LIBRARY_ROADMAP.md#8-production-test-suite-high).

Some databases depend on environment/licence availability. Local validation as documented covers H2/PostgreSQL/MariaDB/MySQL for the library path; MSSQL and Oracle require the appropriate runtime/licence setup. CI coverage is split as described in [docs/TESTING.md](docs/TESTING.md).

## Documentation / process

- Documentation must stay aligned with code. The core/JPA/Quarkus split, JPA/Liquibase schema and ML-DSA-65-only JWT are architectural changes; any future code change must update README/docs in the same change.
- [docs/LIBRARY_ROADMAP.md](docs/LIBRARY_ROADMAP.md) is the single source for the library's production-readiness work. This file records constraints and example non-goals; it is not a second roadmap.
- No formal compliance claim: the project uses FIPS 204 ML-DSA-65 signatures and AES-256-GCM, but this repository alone is not a compliance certification (no audited FIPS module boundary, no SOC/ISO certification artifact).
