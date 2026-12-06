# java-db-sealed-sets

[![CI](https://github.com/philipota/java-db-sealed-sets/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/philipota/java-db-sealed-sets/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)
[![Documentation](https://img.shields.io/badge/docs-GitHub%20Pages-blue.svg)](https://philipota.github.io/java-db-sealed-sets/)

A Java/Quarkus library and reference REST application that store **secret sets** encrypted in a relational database.

This page is written for someone who has never seen the project. It explains what the project does, how to build it, how the modules fit together, how authentication works, and where the deeper documentation lives.

## Table of contents

1. [What this project is](#what-this-project-is)
2. [Project status](#project-status)
3. [Modules](#modules)
4. [Prerequisites](#prerequisites)
5. [Quick start](#quick-start)
6. [How the data is organised](#how-the-data-is-organised)
7. [Architecture](#architecture)
8. [API endpoints (REST example)](#api-endpoints-rest-example)
9. [Authentication (ML-DSA-65)](#authentication-ml-dsa-65)
10. [Master key configuration](#master-key-configuration)
11. [Supported databases and migrations](#supported-databases-and-migrations)
12. [Testing](#testing)
13. [Documentation](#documentation)
14. [Known limits](#known-limits)
15. [License](#license)

## What this project is

An **owner** is a UUID. An owner can own **many secret sets**. Each set is one database row with its own UUID and a label (the label is *not* unique). A set contains a map of `key -> value` strings, for example `{"user": "svc_a", "password": "passA"}`.

Values are encrypted **before** they are written to the database and decrypted **after** they are read. Encryption uses Google Tink with AES-256-GCM. The associated data (AAD) binds each ciphertext to the owning row identity: owner, set id, set name and key version. Moving a ciphertext row to another owner or set, renaming it, or changing its key version makes decryption fail. A per-row key fingerprint also rejects a key substituted under the same version.

The reusable library is implemented with **JPA/Hibernate** (`EntityManager`, JPQL, `@Version`) and **Liquibase** migrations. The reference REST application is built with **Java 17** and **Quarkus 3.15.3**.

Only the secret value map is encrypted. The owner id, set name and key version are stored as unencrypted metadata but are authenticated by the AAD; the key fingerprint is a non-secret key identity. Timestamps and the optimistic-lock version remain unauthenticated metadata.

> In short: *one owner -> many sets; identity = set id; name = label only; secret values are never stored in clear, while the owner id and set name are unencrypted metadata.*

## Project status

- The reusable library (`lib/key-vault-db-core`, `lib/key-vault-db-jpa`, `lib/key-vault-db-quarkus`) targets production use. Its remaining hardening items are tracked in [docs/LIBRARY_ROADMAP.md](docs/LIBRARY_ROADMAP.md).
- The `examples/*` modules are POC skeletons that demonstrate integration. They are not production applications.

## Modules

```text
lib/
  key-vault-db-core/      # Pure Java API: KeyVaultDb, SecretSetInfo, KeyProvider, KeyVaultTableName, ...
  key-vault-db-jpa/       # JPA/Hibernate impl + one Liquibase changelog (six db-kinds)
  key-vault-db-quarkus/   # Quarkus extension: CDI bean, config, FileKeyProvider, Liquibase bootstrap
examples/
  key-vault-db-rest/      # REST app (Quarkus): Swagger, JWT ML-DSA-65, audit, rotation, admin, metrics
  key-vault-db-sample/    # Minimal Java consumer (14 tests)
  key-vault-db-sample-kotlin/ # Minimal Kotlin consumer (14 tests)
pom.xml                   # Aggregator
```

Maven coordinates (main artifacts):

| Artifact | Contents | Consumer |
|---|---|---|
| `com.dbsealedsets:keyvaultdb-core` | Pure Java API, key provider and validation. **Tink only.** | Any JVM application. |
| `com.dbsealedsets:keyvaultdb-jpa` | JPA/Hibernate entity, naming strategy and Liquibase changelog. **No Quarkus.** | Plain Java/JPA applications, on top of `core`. |
| `com.dbsealedsets:keyvaultdb` | Quarkus runtime extension (CDI beans, config, key loading, schema bootstrap). | Quarkus applications. |
| `com.dbsealedsets:keyvaultdb-deployment` | Quarkus build steps (pulled automatically by `keyvaultdb`). | Quarkus applications, transitively. |

Choose **core (and optionally jpa)** for a plain-Java consumer; it never pulls
Quarkus. Choose the **`keyvaultdb` Quarkus extension** for a Quarkus consumer;
do not add `keyvaultdb-deployment` by hand. The core and jpa POMs enforce this
separation with a `bannedDependencies` rule for `io.quarkus:*` and
`io.agroal:*` (transitive included).

## Prerequisites

| Tool | Why | Notes |
|---|---|---|
| JDK 17 | Compile and run | Java 17 target |
| Maven 3.9+ / `./mvnw` | Build and test | Wrapper included |
| Podman/Docker (optional) | Run non-H2 databases locally | Needed for PostgreSQL/MariaDB/MySQL/MSSQL/Oracle tests |

You do **not** need a database to run the default tests: H2 is used for local tests.

## Quick start

```bash
# 1. Build the library modules
./mvnw -f lib/pom.xml clean install

# 2. Run the REST example tests (H2)
./mvnw -f examples/key-vault-db-rest/pom.xml clean test

# 3. Run the sample consumers
./mvnw -f examples/key-vault-db-sample/pom.xml clean test
./mvnw -f examples/key-vault-db-sample-kotlin/pom.xml clean test
```

To run the REST app in dev mode (see `examples/key-vault-db-rest/README.md` and `scripts/start-swagger.sh` for the full dev flow including key/token generation):

```bash
./mvnw -f lib/pom.xml clean install -DskipTests
./mvnw -f examples/key-vault-db-rest/pom.xml quarkus:dev
```

Useful endpoints once running:

- Swagger UI: <http://localhost:8080/q/swagger-ui>
- OpenAPI: <http://localhost:8080/q/openapi>
- Health: <http://localhost:8080/q/health/live> / <http://localhost:8080/q/health/ready>
- Metrics: <http://localhost:8080/q/metrics>

## How the data is organised

```text
owner (UUID)
 ├── secret set (id = UUIDv7, name = "db-prod", key_version = 1, encrypted_blob = ...)
 ├── secret set (id = UUIDv7, name = "db-prod", key_version = 1, encrypted_blob = ...)
 └── secret set (id = UUIDv7, name = "stripe",  key_version = 1, encrypted_blob = ...)
```

Two sets may have the same name. The identity is the set `id`.

The library stores the encrypted set in `[schema.]<table-prefix>secret_sets` (default `kv_secret_sets`). The REST example adds application tables (owners, audit, token/refresh/rate-limit state) managed by its own Liquibase changelog. Timestamps are stored as BIGINT Unix epoch microseconds (UTC), while the API keeps exposing ISO-8601 values.

## Architecture

```mermaid
flowchart LR
    Client["Client / caller"] -->|"Bearer JWT ML-DSA-65"| REST["examples/key-vault-db-rest"]
    REST --> Q["key-vault-db-quarkus"]
    Q --> JPA["key-vault-db-jpa<br/>JpaKeyVaultDb + EntityManager + Liquibase"]
    JPA --> CORE["key-vault-db-core<br/>KeyVaultDb API + KeyProvider"]
    JPA --> DB[("Relational DB")]
    CORE --> TINK["Tink AES-256-GCM<br/>AAD = owner/set/name/key version"]
```

Key points:

- **No manual JDBC SQL for the KV store** in the library code: persistence is handled by `JpaKeyVaultDb` (JPA/JPQL, `@Version`).
- **Liquibase** manages schemas:
  - library: `keyvaultdb_changelog` for the default `kv_secret_sets` table (changelog `classpath:db/keyvaultdb/changelog.yaml`); a custom prefix/schema gets a derived `keyvaultdb_<hash>_chglog` table
  - REST example: Liquibase's default `DATABASECHANGELOG` (changelog `classpath:db/changelog.yaml`)
- **One declarative changelog applied to six db-kinds** for the library: `h2`, `mariadb`, `mssql`, `mysql`, `oracle`, `postgresql`.

## API endpoints (REST example)

The REST example exposes owner-scoped secret-set routes, rotation routes, admin routes (owners, audit, tokens), and auth refresh. All `/api/*` routes except the public `POST /api/auth/refresh` exchange require authentication; owner routes require `sub == {ownerId}` unless the caller has the `admin` group.

Main groups:

| Area | Examples |
|---|---|
| Secret sets | `POST/GET /api/owners/{ownerId}/secret-sets`, `GET/PUT/DELETE .../{id}`, entry routes, `/bulk`, `/count`, `DELETE ?confirm=DELETE_ALL` |
| Rotation | `GET /api/owners/{ownerId}/secret-sets/rotation/status`, `POST /api/owners/{ownerId}/secret-sets/rotation`, `GET/POST /api/admin/rotation` |
| Audit | `GET /api/owners/{ownerId}/audit`, `GET/DELETE /api/admin/audit` |
| Admin owners/tokens | `POST/GET /api/admin/owners`, `POST .../token`, `POST .../token/rotate`, `POST /api/admin/tokens/revoke`, `POST /api/admin/tokens/revoke-all` |
| Auth | `POST /api/auth/refresh` |

See [docs/FULL_DOCUMENTATION.md](docs/FULL_DOCUMENTATION.md) for the full route list and error contract.

## Authentication (ML-DSA-65)

The REST example uses **ML-DSA-65 only** (post-quantum, FIPS 204) for JWT signatures, implemented with **Bouncy Castle 1.79**.

- Token format: `header.payload.signature` (base64url).
- Header: `{"alg":"ML-DSA-65","typ":"JWT"}`.
- No RSA and no hybrid legacy signature header.
- Admin tokens are **minted out of band** (for example with `scripts/MintPqToken.java` / `PqTokenMinter`) using the private key; the service verifies with the public key.
- The service also **signs owner tokens** when an owner is provisioned or its token is rotated, so the running REST example needs both the ML-DSA-65 private and public key files.
- Owner tokens are issued by the admin owner-provisioning routes and carry the owner UUID as `sub`.

Keep signing keys secret. Never commit real keys or tokens.

## Master key configuration

The Key Vault master key encrypts/decrypts secret-set payloads (AES-256-GCM via Tink). Configure it with:

```properties
quarkus.key-vault-db.master-key-path=/secrets/master-key-v2.bin
quarkus.key-vault-db.previous-key-path=/secrets/master-key-v1.bin  # optional
quarkus.key-vault-db.current-version=2
```

The key file must contain exactly 32 raw bytes, or base64 text that decodes to 32 bytes. Missing/invalid keys fail startup with a generic error.

## Supported databases and migrations

| db-kind | Library schema | REST example schema | Automated test coverage |
|---|---|---|---|
| `h2` | yes | yes | CI every run (library + REST + sample) |
| `postgresql` | yes | yes | CI every run (library + REST + sample) |
| `mariadb` | yes | yes | CI every run (library + REST + sample) |
| `mysql` | yes | yes | CI every run (library + REST + sample) |
| `mssql` | yes | yes | CI extended job (library + REST + sample) |
| `oracle` | yes | yes | CI extended job (library + REST + sample) |

Both modules support all six db-kinds. The local script runs the library and REST suites against every selected database:

```bash
SUITE=both DBS="h2 postgres mariadb mysql mssql oracle" ./scripts/test-all-dbs.sh
```

This needs a Docker/Podman runtime. CI coverage for the REST and library suites is split across two jobs: `db-tests` runs `h2`, `postgresql`, `mariadb` and `mysql` on every push/PR; `db-tests-extended` runs `mssql` and `oracle` on every push/PR. The sample jobs (`key-vault-db-tests`, `key-vault-db-tests-extended`) cover the Java sample suite on the same databases.

Notes:
- Every table, column, index and constraint name the project creates is at most 30 characters, so the schema is portable across all supported databases (30 is the tightest historical limit, older Oracle).
- The library uses the `keyvaultdb_changelog` Liquibase table for the default `kv_secret_sets` table; a custom table prefix/schema gets a derived `keyvaultdb_<hash>_chglog` table so physical tables do not share migration state. The lock table is `<changelog>_lk`.
- The REST example uses Liquibase's default `DATABASECHANGELOG` table (lock table `DATABASECHANGELOGLOCK`).
- Both modules support all six db-kinds above, each with one declarative changelog: `classpath:db/keyvaultdb/changelog.yaml` for the library and `classpath:db/changelog.yaml` for the REST example. No per-dialect migration sets exist.
- The REST example declares `h2`, `postgresql` and `mariadb` drivers at runtime; `mysql`, `mssql` and `oracle` drivers are test scope.
- For existing databases, Liquibase `changelogSync`/baseline may be required (see `LIMITES.md`).

## Testing

Verified in this workspace (Surefire reports, per database where applicable):

| Module | Tests |
|---|---:|
| `examples/key-vault-db-rest` | 141 / database |
| `lib/key-vault-db-core` | 7 |
| `lib/key-vault-db-jpa` | 45 / database |
| `examples/key-vault-db-sample` | 15 / database |
| `examples/key-vault-db-sample-kotlin` | 14 / database |

Commands:

```bash
./mvnw -f lib/pom.xml clean test
./mvnw -f examples/key-vault-db-rest/pom.xml clean test
./mvnw -f examples/key-vault-db-sample/pom.xml clean test
./mvnw -f examples/key-vault-db-sample-kotlin/pom.xml clean test
```

For the DB matrix and local container notes, see [docs/TESTING.md](docs/TESTING.md).

## Documentation

- [Full documentation](docs/FULL_DOCUMENTATION.md)
- [Library roadmap](docs/LIBRARY_ROADMAP.md)
- [Integration guide](docs/INTEGRATION.md)
- [Testing](docs/TESTING.md)
- [Releasing](docs/RELEASING.md)
- [Contributing](CONTRIBUTING.md)
- [Security](SECURITY.md)
- [Threat model](docs/THREAT_MODEL.md)
- [Limits](LIMITES.md)
- [Licenses](LICENSES.md)
- [GitHub Pages / MkDocs](docs/PAGES.md)

The documentation site is built with **MkDocs Material** (`mkdocs.yml`).

## Known limits

See [LIMITES.md](LIMITES.md) for the two-scope list: the reusable library's constraints and planned hardening, and the example applications' intentional non-goals. Library production-readiness work is tracked in [docs/LIBRARY_ROADMAP.md](docs/LIBRARY_ROADMAP.md).

## License

MIT — see [LICENSE](LICENSE). Third-party licenses: [LICENSES.md](LICENSES.md).
