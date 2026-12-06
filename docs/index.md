---
title: "Overview"
description: >-
  A Java 17 / Quarkus library and REST example that store secret sets encrypted
  with AES-256-GCM in relational databases using JPA/Hibernate and Liquibase.
---

<div class="hero">
  <h1>java-db-sealed-sets</h1>
  <p class="tagline">Secret sets, encrypted before they ever reach the database.</p>
  <p class="badges">
    <a href="https://github.com/philipota/java-db-sealed-sets/actions/workflows/ci.yml"><img src="https://github.com/philipota/java-db-sealed-sets/actions/workflows/ci.yml/badge.svg?branch=main" alt="CI status"></a>
    <a href="https://github.com/philipota/java-db-sealed-sets/blob/main/LICENSE"><img src="https://img.shields.io/badge/License-MIT-blue.svg" alt="MIT License"></a>
    <img src="https://img.shields.io/badge/Java-17-orange.svg" alt="Java 17">
    <img src="https://img.shields.io/badge/Quarkus-3.15.3-blue.svg" alt="Quarkus 3.15.3">
  </p>
</div>

## What this project is

**java-db-sealed-sets** is a Java library and a Quarkus REST example for storing
named **secret sets** in a relational database. An owner is a UUID. One owner can
have many sets, and each set is a map of string keys to string values.

Values are encrypted with Google Tink **AES-256-GCM** before they are written and
decrypted after they are read. The associated data binds every ciphertext to
exactly one owner, set, name and key version: copying a row to another owner,
set or name, or changing its key version, makes decryption fail.

> One owner -> many sets. The set id is the identity; the label is only a label.
> Secret values are never stored in clear; the owner id and set name are unencrypted metadata.

> **Project status.** The reusable library (`lib/key-vault-db-core`, `lib/key-vault-db-jpa`,
> `lib/key-vault-db-quarkus`) targets production use; remaining hardening is tracked in
> [LIBRARY_ROADMAP.md](LIBRARY_ROADMAP.md). The `examples/*` modules are POC skeletons that
> demonstrate integration; they are not production applications.

## Features

- **Authenticated encryption** — Tink AES-256-GCM, 32-byte master key, AAD over owner, set, name and key version.
- **JPA/Hibernate implementation** — `JpaKeyVaultDb` uses `EntityManager`/JPQL and `@Version` (no manual JDBC SQL in the library).
- **Liquibase migrations** — library schema in `keyvaultdb_changelog` (a custom prefix/schema gets a derived `keyvaultdb_<hash>_chglog`); REST example application schema in Liquibase's default `DATABASECHANGELOG`.
- **6 db-kinds** — `h2`, `mariadb`, `mssql`, `mysql`, `oracle`, `postgresql`, each covered by one declarative Liquibase changelog per module.
- **Quarkus extension** — inject `KeyVaultDb` via CDI (`quarkus.key-vault-db.*` config).
- **ML-DSA-65 JWTs (REST example)** — post-quantum signatures only (Bouncy Castle), no RSA/SmallRye JWT.
- **Audit & rotation (REST example)** — audited operations, owner/global rotation, admin token revocation.
- **Examples** — REST app, Java sample (14 tests), Kotlin sample (14 tests).

## Architecture

```mermaid
flowchart TD
    A["Client"] -->|"Bearer JWT (ML-DSA-65)"| B["examples/key-vault-db-rest"]
    B --> C["key-vault-db-quarkus<br/>CDI + config + FileKeyProvider"]
    C --> D["key-vault-db-jpa<br/>JpaKeyVaultDb + EntityManager + Liquibase"]
    D --> E["key-vault-db-core<br/>KeyVaultDb / KeyProvider / model"]
    D --> F[("Database")]
    E --> G["Tink AES-256-GCM"]
```

## Quick start

```bash
git clone https://github.com/philipota/java-db-sealed-sets.git
cd java-db-sealed-sets
./mvnw -f lib/pom.xml clean install
./mvnw -f examples/key-vault-db-rest/pom.xml clean test
```

For the dev Swagger flow (generates local dev keys and a short-lived admin token), run:

```bash
./scripts/start-swagger.sh
```

Open:

- Swagger UI: <http://localhost:8080/q/swagger-ui/>
- OpenAPI: <http://localhost:8080/q/openapi>
- Health: <http://localhost:8080/q/health/ready>
- Metrics: <http://localhost:8080/q/metrics>

## Reusable library

```xml
<dependency>
  <groupId>com.dbsealedsets</groupId>
  <artifactId>keyvaultdb</artifactId>
  <version>1.0.0</version>
</dependency>
```

```properties
quarkus.key-vault-db.master-key-path=/secrets/master-key.bin
quarkus.key-vault-db.table-prefix=kv_
quarkus.key-vault-db.schema=
```

```java
@Inject KeyVaultDb db;

UUID setId = db.createSet(ownerId, "api-keys", Map.of("stripe", "..."));
Map<String, String> secrets = db.readSet(ownerId, setId);
db.updateEntry(ownerId, setId, "stripe", "rotated");
List<SecretSetInfo> sets = db.listSets(ownerId, 0, 100); // one metadata page
db.deleteSet(ownerId, setId);
```

See the [integration guide](INTEGRATION.md) and module READMEs.

## Database matrix

The library and the REST example each ship one declarative Liquibase changelog
and support all six db-kinds: `h2`, `mariadb`, `mssql`, `mysql`, `oracle`,
`postgresql`. No per-dialect migration sets exist.

All six can be exercised locally with
`SUITE=both DBS="h2 postgres mariadb mysql mssql oracle" ./scripts/test-all-dbs.sh`,
which runs the library and REST suites on each database. CI's `db-tests` job runs
h2/postgresql/mariadb/mysql on every push/PR, and `db-tests-extended` runs
mssql/oracle on every push/PR; each job runs both suites against the same
container in one invocation.

## Tests (workspace)

Counts are per database where the suite is database-backed.

| Module | Tests |
|---|---:|
| `examples/key-vault-db-rest` | 141 / database |
| `lib/key-vault-db-core` | 7 |
| `lib/key-vault-db-jpa` | 45 / database |
| `examples/key-vault-db-sample` | 15 / database |
| `examples/key-vault-db-sample-kotlin` | 14 / database |

## Documentation

- [Full documentation](FULL_DOCUMENTATION.md)
- [Library roadmap](LIBRARY_ROADMAP.md)
- [Integration guide](INTEGRATION.md)
- [Testing](TESTING.md)
- [Security](https://github.com/philipota/java-db-sealed-sets/blob/main/SECURITY.md)
- [Threat model](THREAT_MODEL.md)
- [Limits](https://github.com/philipota/java-db-sealed-sets/blob/main/LIMITES.md)
- [Licenses](https://github.com/philipota/java-db-sealed-sets/blob/main/LICENSES.md)

## License

[MIT](https://github.com/philipota/java-db-sealed-sets/blob/main/LICENSE)
