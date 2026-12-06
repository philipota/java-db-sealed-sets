---
title: "Testing"
---

# Testing

This page documents how to run tests for the library and the examples, and the database coverage matrix.

## Quick reference

| Goal | Command |
|---|---|
| Build & test library modules | `./mvnw -f lib/pom.xml clean test` |
| Test REST example (H2 default) | `./mvnw -f examples/key-vault-db-rest/pom.xml clean test` |
| Test Java sample | `./mvnw -f examples/key-vault-db-sample/pom.xml clean test` |
| Test Kotlin sample | `./mvnw -f examples/key-vault-db-sample-kotlin/pom.xml clean test` |
| Build docs locally | `pip install -r requirements-docs.txt && mkdocs build --strict` |

## Verified test counts (this workspace)

Counts come from Surefire reports in this workspace:

| Module | Tests | Notes |
|---|---:|---|
| `examples/key-vault-db-rest` | 139 | `@QuarkusTest` / REST Assured |
| `lib/key-vault-db-core` | 6 | Unit tests (table name/validation) |
| `lib/key-vault-db-jpa` | 7 | JPA + Liquibase against H2, with Hibernate `validate` |
| `examples/key-vault-db-sample` | 14 | Quarkus consumer, H2 by default |
| `examples/key-vault-db-sample-kotlin` | 14 | Kotlin Quarkus consumer, H2 by default |

## Prerequisites

| Requirement | Needed for |
|---|---|
| JDK 17 | All modules |
| Maven 3.9+ / `./mvnw` | Build/test |
| Docker or Podman | Running non-H2 databases locally |
| Python 3.12+ (optional) | MkDocs docs build |

## Library tests

```bash
./mvnw -f lib/pom.xml clean test
```

This builds/tests the core + JPA + Quarkus extension modules. The JPA module applies the Liquibase changelog against H2 and validates the JPA mapping with Hibernate `validate`.

## REST example tests

```bash
./mvnw -f examples/key-vault-db-rest/pom.xml clean test
```

The REST example uses Quarkus test configuration (H2 by default) and covers auth (ML-DSA-65), CRUD, audit, rotation, admin routes, rate limiting, metrics and error contracts.

## Sample tests

Install the library first when testing samples standalone:

```bash
./mvnw -f lib/pom.xml clean install -DskipTests
./mvnw -f examples/key-vault-db-sample/pom.xml clean test
./mvnw -f examples/key-vault-db-sample-kotlin/pom.xml clean test
```

## Database matrix

The library and the REST example each ship one declarative Liquibase changelog and support all six `db-kind` values.

| db-kind | Typical local image | Licence / note | Automated coverage |
|---|---|---|---|
| `h2` | in-memory | EPL/MPL (H2) | CI every run (REST + sample); local script |
| `postgresql` | `postgres:16` | PostgreSQL licence (permissive) | CI every run (REST + sample); local script |
| `mariadb` | `mariadb:11` | GPLv2 (server image) | CI every run (REST + sample); local script |
| `mysql` | `mysql:8.4` | GPL (server image) | CI every run (REST + sample); local script |
| `mssql` | `mcr.microsoft.com/mssql/server:2022-latest` | Microsoft EULA (Developer image) | CI extended job (REST + sample); local script |
| `oracle` | `gvenzl/oracle-free:23-slim-faststart` | Oracle Free Use terms | CI extended job (REST + sample); local script |

Notes:

- All six db-kinds can be exercised locally with `DBS="h2 postgres mariadb mysql mssql oracle" ./scripts/test-all-dbs.sh`, which runs the REST suite against each selected database. A Docker/Podman runtime is required.
- Both modules support all six db-kinds with one declarative changelog each: `classpath:db/keyvaultdb/changelog.yaml` (library, `keyvaultdb_changelog`) and `classpath:db/changelog.yaml` (REST example, `DATABASECHANGELOG`). No per-dialect migration sets exist.
- The Kotlin sample still ships test-scope drivers for `h2`, `postgresql` and `mariadb` only.
- The CI split for the REST suite is: `db-tests` runs h2/postgresql/mariadb/mysql on every push/PR, and `db-tests-extended` runs mssql/oracle on every push/PR. The sample/library jobs (`key-vault-db-tests`, `key-vault-db-tests-extended`) cover the sample suite on the same databases.

## Running with a specific datasource

For Quarkus tests/samples you can override datasource properties:

```bash
./mvnw -f examples/key-vault-db-sample/pom.xml clean test \
  -Dquarkus.datasource.db-kind=postgresql \
  -Dquarkus.datasource.jdbc.url=jdbc:postgresql://localhost:5432/secrets \
  -Dquarkus.datasource.username=secrets \
  -Dquarkus.datasource.password=secrets
```

Use the JDBC driver/dependency and URL appropriate for the selected db-kind.

## Documentation checks

```bash
pip install -r requirements-docs.txt
mkdocs build --strict
```

The docs use MkDocs Material. Mermaid diagrams use standard fenced `mermaid` blocks; the page adds local JS/CSS helpers for zoom/copy/export.

## Troubleshooting

| Symptom | Likely cause | Fix |
|---|---|---|
| DB container not reachable | Docker/Podman daemon/socket unavailable | Start runtime; for H2-only run use H2 |
| Port conflict | Local DB already running | Stop conflicting container or change mapped port |
| Liquibase `changelogSync`/baseline error on old DB | Existing schema/changelog mismatch | Review `changelogSync`/baseline strategy (see `LIMITES.md`) |
| `Master key unavailable` | Missing/invalid key path in config | Provide a valid 32-byte key file or base64 value as configured |
| `podman`/`gh` not found inside the Flatpak sandbox | OpenCode runs in a sandbox; host binaries are not on `PATH` | Create `flatpak-spawn --host <tool>` wrappers in `~/.local/bin`, or run `source scripts/agent-env.sh` before the scripts |
