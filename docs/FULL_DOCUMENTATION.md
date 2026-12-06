---
title: "Full documentation"
---

# java-db-sealed-sets — Full documentation

> Beginner-friendly reference for the current code in `main`.
>
> This revision was verified against the code: module dependencies, JPA entity and Liquibase changelog, JWT claims, REST routes, configuration keys and test counts.
> This document describes the **current** implementation (JPA/Hibernate + Liquibase + ML-DSA-65 JWT). It is intentionally honest about limits.

## Scope

The reusable library (`lib/key-vault-db-core`, `lib/key-vault-db-jpa`, `lib/key-vault-db-quarkus`) targets production use; its remaining hardening items are tracked in [LIBRARY_ROADMAP.md](LIBRARY_ROADMAP.md). The `examples/*` modules are POC skeletons that demonstrate integration. They are not production applications, and their missing auth/ops/scale features are non-goals, not library defects. See [LIMITES.md](https://github.com/philipota/java-db-sealed-sets/blob/main/LIMITES.md) for both lists.

## How to use this document

| If you are... | Read first |
|---|---|
| New to the project | [Orientation](#1-orientation), [Newcomer guide](#2-newcomer-guide) |
| Integrating the library | [Architecture](#3-architecture), [Integration guide](INTEGRATION.md) |
| Working on the REST API | [REST API reference](#8-rest-api-reference), [Authentication and authorisation](#7-authentication-and-authorisation) |
| Operating/deploying | [Database and migrations](#11-database-and-migrations), [Security](https://github.com/philipota/java-db-sealed-sets/blob/main/SECURITY.md), [Testing](#12-testing) |

---

## 1. Orientation

### What the project does

The project stores **secret sets** (maps of `key -> value` strings) encrypted in a relational database.

- An **owner** is a UUID.
- An owner can have many **secret sets**.
- Each set has its own UUID (`id`) and a `name` label (not unique).
- Values are encrypted with **Google Tink AES-256-GCM** before storage.
- The AAD binds ciphertext to `ownerId`, `setId`, `name` and `keyVersion`, so a ciphertext cannot be decrypted for another owner/set, or under a different name or key version.

### Main components

| Component | Path | Role |
|---|---|---|
| Core API | `lib/key-vault-db-core/` | Pure Java contracts (`KeyVaultDb`, `SecretSetInfo`, `KeyProvider`, `KeyVaultTableName`). |
| JPA implementation | `lib/key-vault-db-jpa/` | `JpaKeyVaultDb` (EntityManager/JPQL/`@Version`) + one Liquibase changelog. |
| Quarkus extension | `lib/key-vault-db-quarkus/` | CDI wiring, config, `FileKeyProvider`, schema/Liquibase bootstrap integration. |
| REST example | `examples/key-vault-db-rest/` | Quarkus REST app with JWT ML-DSA-65, audit, rotation, admin, metrics. |
| Java sample | `examples/key-vault-db-sample/` | Minimal consumer. |
| Kotlin sample | `examples/key-vault-db-sample-kotlin/` | Minimal Kotlin consumer. |

### What changed (important)

- The old monolithic `src/` layout is gone; code is split into `lib/` and `examples/`.
- The Key Vault store is no longer manual JDBC SQL. It uses **JPA/Hibernate**.
- Schema management uses **Liquibase** (one declarative changelog per module).
- REST auth uses **ML-DSA-65 only** (post-quantum, single signature scheme).
- Docs site uses **MkDocs Material** (not Jekyll).

---

## 2. Newcomer guide

### Quick build

```bash
./mvnw -f lib/pom.xml clean install
./mvnw -f examples/key-vault-db-rest/pom.xml clean test
```

### Quick local REST dev

```bash
./mvnw -f lib/pom.xml clean install -DskipTests
./scripts/start-swagger.sh
```

Open Swagger UI: `http://localhost:8080/q/swagger-ui/`.

### Basic mental model

```text
Owner (UUID)
  -> Secret set (UUID, name)
      -> encrypted JSON-like map {"key":"value", ...}
```

Only the secret value map is encrypted. The `owner_id`, `name`, `key_version`, timestamps and optimistic-lock `version` remain unencrypted metadata in the database.

---

## 3. Architecture

### Module map (new)

```mermaid
flowchart TD
    subgraph Examples
      REST["examples/key-vault-db-rest<br/>REST API / Swagger / Auth / Audit / Rotation"]
      SJ["examples/key-vault-db-sample<br/>Java consumer"]
      SK["examples/key-vault-db-sample-kotlin<br/>Kotlin consumer"]
    end
    subgraph Library
      Q["key-vault-db-quarkus<br/>Quarkus extension<br/>CDI + config + FileKeyProvider"]
      J["key-vault-db-jpa<br/>JpaKeyVaultDb<br/>EntityManager + JPQL + @Version<br/>Liquibase changelog"]
      C["key-vault-db-core<br/>KeyVaultDb API<br/>SecretSetInfo / KeyProvider / KeyVaultTableName"]
    end
    DB[("Relational database")]
    T["Tink AES-256-GCM<br/>AAD = owner/set/name/key version"]
    REST --> Q
    SJ --> Q
    SK --> Q
    Q --> J
    J --> C
    J --> DB
    C --> T
```

### Dependency direction

- `key-vault-db-core` has no Quarkus/JPA/Liquibase dependency.
- `key-vault-db-jpa` implements the core API using JPA/Hibernate.
- `key-vault-db-quarkus` exposes the JPA implementation as a Quarkus CDI extension.
- Examples depend on the library; the REST example adds HTTP/auth/audit concerns.

### Runtime data flow (REST example)

```mermaid
sequenceDiagram
    participant Client
    participant Auth as AuthFilter
    participant API as REST Resource
    participant KV as KeyVaultDb
    participant EM as EntityManager
    participant DB as Database
    Client->>Auth: Bearer JWT (ML-DSA-65)
    Auth->>Auth: verify signature + claims + revocation/version
    Auth->>API: authorized request
    API->>KV: create/read/update/delete (JpaKeyVaultDb)
    KV->>KV: encrypt/decrypt with Tink (AAD owner/set/name/key version)
    KV->>EM: persist/find/query/lock
    EM->>DB: SQL (via Hibernate)
    DB-->>EM: rows
    EM-->>KV: entities
    KV-->>API: result
    API-->>Client: JSON response
```

---

## 4. Domain and data model

### Core domain

| Concept | Description |
|---|---|
| Owner | UUID identifying the tenant/owner of secret sets. |
| Secret set | One encrypted row identified by UUID `id`, with a non-unique `name`. |
| Secret payload | `Map<String, String>` encoded/encrypted as a blob. |
| Key version | Integer version stored with the row to select the correct master key. |

### Library table

Default physical table: `kv_secret_sets` (configurable prefix/schema).

Typical columns:

| Column | Meaning |
|---|---|
| `id` | Set UUID (UUIDv7 generated on create). |
| `owner_id` | Owner UUID. |
| `name` | Label (not unique). |
| `key_version` | Master key version used to encrypt the blob. |
| `encrypted_blob` | Base64-encoded encrypted payload. |
| `version` | Optimistic lock version (`@Version`). |
| `created_at` / `updated_at` | Timestamps. |

UUIDs are stored as `VARCHAR(36)`.

### REST example tables (application)

The REST example manages its own schema with one Liquibase changelog (`classpath:db/changelog.yaml`, history table `DATABASECHANGELOG`), including owners/audit/token/refresh/rate-limit related tables.

---

## 5. Cryptography

### Secret encryption

- Algorithm: AES-256-GCM via Google Tink `Aead`.
- AAD: length-prefixed frame (`KVDB-AAD-2`, owner, set, name, key version) that binds ciphertext to the full row identity.
- Payload encoding: stable binary codec (`SecretCodec`) for `Map<String,String>`.
- Decryption failures, wrong owner and missing set currently surface as the single `KeyVaultDbException` type with a generic message. Typed error codes (`NOT_FOUND_OR_DENIED`, `KEY_VERSION_UNSUPPORTED`, `UNREADABLE`, `VALIDATION`, `CONFLICT`, `TRANSIENT`) are on the roadmap ([item 4](LIBRARY_ROADMAP.md#4-input-limits-and-error-taxonomy-high)).

### Master keys

- Provided by `KeyProvider`.
- Quarkus extension default implementation: `FileKeyProvider`.
- Current key used for writes; optional previous key used for reads of old `key_version`.
- Only `currentVersion` and `currentVersion - 1` are accepted.

---

## 6. Master key loading

Configuration (`quarkus.key-vault-db.*`):

| Property | Meaning |
|---|---|
| `master-key-path` | Current key file (required). |
| `previous-key-path` | Previous key file (optional). |
| `current-version` | Logical version for new writes (default `1`). |
| `table-prefix` | Table prefix (default `kv_`). |
| `schema` | Optional schema (must exist). |

Key file format: exactly 32 raw bytes, or base64 text decoding to 32 bytes.

Invalid/missing key => startup fails with a generic error.

### REST example configuration

The extension keys above configure the encrypted set storage. The REST example
adds application/auth keys (defaults shown from `application.properties`):

| Property | Default | Meaning |
|---|---|---|
| `quarkus.liquibase.migrate-at-start` | `true` | Apply the REST example's application changelog at startup. |
| `quarkus.liquibase.change-log` | `db/changelog.yaml` | Application changelog (`classpath:db/changelog.yaml`). |
| `DATABASECHANGELOG` (Liquibase default) | — | Application changelog history table; override with `quarkus.liquibase.database-change-log-table` if needed. |
| `secrets.jwt.pq.private-key-path` | `/secrets/pq-private-key.bin` | ML-DSA-65 private key (PKCS#8, raw or PEM); required to sign owner tokens. |
| `secrets.jwt.pq.public-key-path` | `/secrets/pq-public-key.bin` | ML-DSA-65 public key (X.509, raw or PEM); required to verify tokens. |
| `secrets.jwt.issuer` | `java-db-sealed-sets` | Expected JWT `iss`. |
| `secrets.jwt.audience` | `java-db-sealed-sets` | Expected JWT `aud`. |
| `secrets.owner-token.ttl-seconds` | `3600` | Owner access-token lifetime. |
| `secrets.owner-token.refresh-ttl-seconds` | `2592000` | Refresh-token lifetime (30 days). |
| `secrets.auth.revocation-ttl-seconds` | `86400` | Retention of revoked `jti` entries. |
| `secrets.auth.cleanup.enabled` / `.cron` | `true` / `0 30 3 * * ?` | Token cleanup scheduler. |
| `secrets.audit.retention-days` | `90` | Audit retention window. |
| `secrets.audit.purge.enabled` / `.cron` | `true` / `0 15 3 * * ?` | In-process audit purge scheduler. |
| `secrets.rate-limit.enabled` | `true` | Enable the DB-backed rate limiter. |
| `secrets.rate-limit.max-requests-per-minute` | `120` | Fixed-window limit per principal/IP. |
| `secrets.rate-limit.trust-proxy` | `false` | Trust `X-Forwarded-For` for the client IP. |
| `secrets.rate-limit.cleanup.enabled` / `.cron` | `true` / `0 5 * * * ?` | Rate-limit counter cleanup scheduler. |

The `secrets.master-key.*` properties still present in `application.properties`
are legacy and are **not** used by the extension storage path; secret-set
encryption is configured by `quarkus.key-vault-db.*`. Standard Quarkus keys
(`quarkus.datasource.*`, `quarkus.smallrye-openapi.path=openapi`, Swagger/CORS
profile settings) keep their usual meaning.

Profile notes: `%dev` uses the `java-db-sealed-sets-dev` issuer/audience and PQ
keys under `../../secrets/`; `%prod` disables Swagger UI by default
(`quarkus.swagger-ui.always-include=false`) and CORS (`quarkus.http.cors=false`).

---

## 7. Authentication and authorisation

### JWT (REST example)

- Algorithm: **ML-DSA-65 only** (FIPS 204), Bouncy Castle.
- Token format: `header.payload.signature`.
- Header: `{"alg":"ML-DSA-65","typ":"JWT"}`.
- Claims issued: `iss`, `aud`, `sub` (owner UUID), `groups`, `iat`, `exp`, `jti`, `tv` (owner token version).
- The service verifies `iss`, `aud`, `sub`, `exp`, the optional `nbf`, the signature, the `jti` denylist and (for owner tokens) `tv`; `iat` is used for the global admin cutoff.
- Owner access tokens default to a 3600 s TTL and refresh tokens to 30 days.
- No RSA and no hybrid signature format.

### Token roles

| Token type | Typical claims | Access |
|---|---|---|
| Owner token | `sub=<owner UUID>`, user group/role | Own `/api/owners/{ownerId}/...` routes only |
| Admin token | admin group/role | Admin routes and owner routes (bypass owner match) |

### Issuance model

- Admin tokens are minted out of band (`PqTokenMinter` / `scripts/MintPqToken.java`).
- Owner tokens are issued/re-issued/rotated by admin endpoints; the service signs them with the configured ML-DSA-65 private key, so both the private and public key files are required.
- Refresh tokens can be rotated via `/api/auth/refresh` (see code for exact contract).

### Revocation / protections

- Per-token revocation by `jti`.
- Global admin cutoff (`revoke-all`).
- Owner token version bump on rotation.
- DB-backed rate limiting on `/api/*`.

---

## 8. REST API reference

Base URL (dev): `http://localhost:8080`

### Secret-set routes (owner scope)

| Method | Path |
|---|---|
| POST | `/api/owners/{ownerId}/secret-sets?name=...` |
| POST | `/api/owners/{ownerId}/secret-sets/bulk` |
| GET | `/api/owners/{ownerId}/secret-sets` |
| GET | `/api/owners/{ownerId}/secret-sets/count` |
| GET | `/api/owners/{ownerId}/secret-sets/{id}` |
| GET | `/api/owners/{ownerId}/secret-sets/{id}/entries/{key}` |
| PUT | `/api/owners/{ownerId}/secret-sets/{id}` |
| PUT | `/api/owners/{ownerId}/secret-sets/{id}/entries/{key}` |
| DELETE | `/api/owners/{ownerId}/secret-sets/{id}/entries/{key}` |
| DELETE | `/api/owners/{ownerId}/secret-sets/{id}` |
| DELETE | `/api/owners/{ownerId}/secret-sets?confirm=DELETE_ALL` |

`GET /api/owners/{ownerId}/secret-sets` accepts `page` (0-based), `size` (1..100,
default 20), `name` (label filter) and `sort` (`name|createdAt|updatedAt,asc|desc`).

### Rotation

| Method | Path |
|---|---|
| GET | `/api/owners/{ownerId}/secret-sets/rotation/status` |
| POST | `/api/owners/{ownerId}/secret-sets/rotation` |
| GET | `/api/admin/rotation` |
| POST | `/api/admin/rotation` |

### Audit

| Method | Path |
|---|---|
| GET | `/api/owners/{ownerId}/audit` |
| GET | `/api/admin/audit` |
| DELETE | `/api/admin/audit?before=<ISO-8601>&confirm=PURGE_AUDIT` |

### Admin owners / auth / tokens

| Method | Path |
|---|---|
| POST | `/api/admin/owners` |
| GET | `/api/admin/owners` |
| POST | `/api/admin/owners/{ownerId}/token` |
| POST | `/api/admin/owners/{ownerId}/token/rotate` |
| POST | `/api/auth/refresh` |
| POST | `/api/admin/tokens/revoke` |
| POST | `/api/admin/tokens/revoke-all` |

`POST /api/auth/refresh` is the only public `/api/*` route; all others require a
bearer token, and `/api/admin/*` requires the `admin` group.

### Error contract

Errors use a JSON payload `{"error": ..., "message": ..., "requestId": ...}`. The
`error` value is stable; `message` is generic and `requestId` matches the
`X-Request-Id` response header.

| Status | `error` |
|---|---|
| 400 | `validation` |
| 401 | `unauthorized` |
| 403 | `forbidden` |
| 404 | `not_found` |
| 409 | `conflict` |
| 409 | `key_version_unsupported` |
| 429 | `rate_limited` |
| 500 | `internal` |
| 503 | `unavailable` |

See OpenAPI/Swagger for schemas.

---

## 9. Key rotation

Rotation re-encrypts stored sets from the previous key version to the current key version.

- `needsRotation` means rows still use an older key version.
- The REST example exposes rotation endpoints per owner and globally (admin). It lists set metadata, skips sets already on the current version and calls `KeyVaultDb.rotateSet(ownerId, setId)` for each stale set; the library performs the row lock, decrypt, re-encrypt and `key_version` update in one transaction.
- The reusable library exposes `rotateSet`, `rotateOwnerSets` and `countSetsNeedingRotation`. Atomic rotation is implemented; real multi-instance concurrency coverage is [roadmap item 1](LIBRARY_ROADMAP.md#1-atomic-concurrency-safe-rotation-blocker) `in progress`.
- Keep the previous master key configured until rotation is complete; an older ciphertext can still be read (and replayed) while that key is configured.

---

## 10. Audit

The REST example records sensitive actions (CRUD, rotation, admin actions, auth/rate-limit related events, purge). Audit is stored in DB and can be queried through the owner/admin audit endpoints; only the admin endpoint can purge. Purge is destructive; there is no WORM/signed export in this repository.

---

## 11. Database and migrations

Timestamps are stored as BIGINT Unix epoch microseconds (UTC), while the API keeps exposing ISO-8601 values.

### Liquibase

| Scope | Changelog | Changelog table |
|---|---|---|
| Library (`key-vault-db-jpa`) | `classpath:db/keyvaultdb/changelog.yaml`, applied programmatically by `KeyVaultSchemaMigrator` | `keyvaultdb_changelog` for the default `kv_secret_sets` table; a custom prefix/schema gets a derived `keyvaultdb_<hash>_chglog` table. The lock table is `<changelog>_lk`. |
| REST example | `classpath:db/changelog.yaml`, applied by the Quarkus Liquibase extension | Liquibase's default `DATABASECHANGELOG` (lock table `DATABASECHANGELOGLOCK`). |

### Supported db-kinds

`h2`, `mariadb`, `mssql`, `mysql`, `oracle`, `postgresql` — both the library and the REST example support all six with one declarative changelog each. No per-dialect migration sets exist anywhere.

Every table, column, index and constraint name the project creates is at most 30 characters, so the same schema is portable across all supported databases.

### Validation status

- Local: `SUITE=both DBS="h2 postgres mariadb mysql mssql oracle" ./scripts/test-all-dbs.sh` runs the library and REST suites on all six (Docker/Podman required).
- CI coverage for the REST and library suites (`db-tests`/`db-tests-extended`): `db-tests` runs `h2`/`postgresql`/`mariadb`/`mysql` on every push/PR; `db-tests-extended` runs `mssql`/`oracle` on every push/PR. Both jobs run the library JPA suite after the REST suite. The sample jobs (`key-vault-db-tests`, `key-vault-db-tests-extended`) cover the Java sample suite on the same databases.
- The REST example declares `h2`/`postgresql`/`mariadb` drivers at runtime and `mysql`/`mssql`/`oracle` at test scope; the application changelog itself covers all six db-kinds.
- Java contains no SQL statements: `OwnerProvisioner`/`OwnerInserter` use JPA and `RateLimitService`/`RateLimitCounterStore` use JPQL.

### Baseline note

For existing databases created before the current Liquibase changelog layout, a Liquibase `changelogSync` or baseline may be required. Handle carefully.

---

## 12. Testing

### Current workspace counts (Surefire, per database where applicable)

| Module | Tests |
|---|---:|
| `examples/key-vault-db-rest` | 141 / database |
| `lib/key-vault-db-core` | 7 |
| `lib/key-vault-db-jpa` | 45 / database |
| `examples/key-vault-db-sample` | 15 / database |
| `examples/key-vault-db-sample-kotlin` | 14 / database |

### Commands

```bash
./mvnw -f lib/pom.xml clean test
./mvnw -f examples/key-vault-db-rest/pom.xml clean test
./mvnw -f examples/key-vault-db-sample/pom.xml clean test
./mvnw -f examples/key-vault-db-sample-kotlin/pom.xml clean test
```

See [TESTING.md](TESTING.md) for DB matrix details.

---

## 13. Observability

The REST example exposes Quarkus health and metrics endpoints:

- `/q/health/live`
- `/q/health/ready`
- `/q/metrics`
- `/q/openapi`
- `/q/swagger-ui`

Metrics include business/rotation/rate-limit related counters (see code and `/q/metrics` output).

---

## 14. Security notes

- Do not commit real keys or tokens.
- JWT is ML-DSA-65 only.
- Admin tokens are minted out of band.
- Master key files must be protected (read-only mount, least privilege).
- Review [SECURITY.md](https://github.com/philipota/java-db-sealed-sets/blob/main/SECURITY.md) and [THREAT_MODEL.md](THREAT_MODEL.md).

---

## 15. Limits and roadmap

See [LIMITES.md](https://github.com/philipota/java-db-sealed-sets/blob/main/LIMITES.md) for the two-scope list: library constraints and example non-goals.

Library production-readiness work — atomic rotation, optional schema bootstrap, naming/schema correctness, input limits and typed errors, bounded listing, key lifecycle, packaging and production tests — is tracked in [LIBRARY_ROADMAP.md](LIBRARY_ROADMAP.md).

Example non-goals include no OIDC/JWKS federation, admin tokens minted out of band, no hot PQ key rollover, destructive audit purge without WORM/SIEM, in-memory pagination and fail-open DB-backed rate limiting.

---

## 16. Reference

- [README](https://github.com/philipota/java-db-sealed-sets/blob/main/README.md)
- [Library roadmap](LIBRARY_ROADMAP.md)
- [Integration](INTEGRATION.md)
- [Testing](TESTING.md)
- [Security](https://github.com/philipota/java-db-sealed-sets/blob/main/SECURITY.md)
- [Threat model](THREAT_MODEL.md)
- [Limits](https://github.com/philipota/java-db-sealed-sets/blob/main/LIMITES.md)
- [Licenses](https://github.com/philipota/java-db-sealed-sets/blob/main/LICENSES.md)
- [Pages/MkDocs](PAGES.md)
