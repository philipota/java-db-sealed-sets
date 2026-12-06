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

## Test isolation

The suites are **order-independent** and do not share mutable data between
tests:

- **One database container per CI leg.** The scripts and CI start (or receive)
  a single container for the selected database and run every suite of that leg
  against it.
- **REST example: each test gets its own data space.** `DbResetExtension` runs
  before every `@QuarkusTest` method and truncates the application tables and
  the physical key-vault table (`<table-prefix>secret_sets`, default
  `kv_secret_sets`) with portable `TRUNCATE TABLE` statements. A table that does
  not exist yet is skipped; any other SQL error fails the test.
- **Library JPA suite: a unique table prefix per test.** Every test creates its
  own physical table (for example `tabcde_secret_sets`) and drops it afterwards.
  The prefix is the per-test data space and is portable to Oracle as well, where
  a schema is a user rather than a cheap per-test namespace.
- **Samples: unique owners per test.** The Java and Kotlin sample tests use fresh
  owner UUIDs and remove the rows they create, so they neither see nor leave data
  behind for another test.

JUnit parallel execution is enabled for the **library JPA module only**: test
classes run concurrently on 4 threads, while methods inside a class run
sequentially. Because test output is redirected to a file per class, the
reports are readable under `lib/key-vault-db-jpa/target/surefire-reports/`
(`*-output.txt`). REST and sample tests remain sequential: they share one
Quarkus application instance per test run, and their guarantee is order
independence, not concurrent threads.

## Verified test counts (this workspace)

Counts come from Surefire reports and are **per database**: the default H2 build
runs each suite once, while `./scripts/test-all-dbs.sh` re-runs the same suites
against every selected database.

| Module | Tests | Notes |
|---|---:|---|
| `examples/key-vault-db-rest` | 141 / database | `@QuarkusTest` / REST Assured, all six databases |
| `lib/key-vault-db-core` | 6 | Unit tests (table name/validation), database-independent |
| `lib/key-vault-db-jpa` | 45 / database | JPA + Liquibase on each of h2, postgresql, mariadb, mysql, mssql, oracle (includes held/stale changelog-lock tests) |
| `examples/key-vault-db-sample` | 15 / database | Quarkus consumer, all six databases |
| `examples/key-vault-db-sample-kotlin` | 14 / database | Kotlin Quarkus consumer, h2/postgresql/mariadb |

The library's JPA suite therefore runs 45 tests on each of the six supported
databases (270 test executions per full matrix), and the REST suite runs 141 on
each (846 test executions per full matrix).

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

This builds/tests the core + JPA + Quarkus extension modules. Without extra
properties the JPA suite uses a unique in-memory H2 database per test, applies
the Liquibase changelog, and validates the JPA mapping with Hibernate
`validate`. The JPA module runs four test classes at a time (methods within a
class stay sequential) and writes one log per class to
`lib/key-vault-db-jpa/target/surefire-reports/*-output.txt`.

To run the same 45 JPA tests against another database, point `TestDatabase` at
it:

```bash
./mvnw -f lib/pom.xml test \
  -Dkvdb.test.db-kind=postgresql \
  -Dkvdb.test.jdbc.url=jdbc:postgresql://localhost:5432/secrets \
  -Dkvdb.test.username=secrets \
  -Dkvdb.test.password=secrets
```

Every test uses a random table prefix and drops its table plus its derived
changelog/lock tables afterwards, so tests are isolated even when they share one
server database. The supported `kvdb.test.db-kind` values are the same six
Quarkus kinds: `h2`, `postgresql`, `mariadb`, `mysql`, `mssql`, `oracle`.

The easiest way to run the full matrix is the database script:

```bash
SUITE=lib  DBS="h2 postgres mariadb mysql mssql oracle" ./scripts/test-all-dbs.sh
SUITE=both DBS="h2 postgres" ./scripts/test-all-dbs.sh   # REST then library
```

`SUITE=rest` (the default) runs only the REST suite, `SUITE=lib` runs only the
library JPA suite, and `SUITE=both` runs the REST and then the library suite
against the same prepared database. The script reuses one container per
database. For H2 it passes the shared in-memory JDBC URL; when that property is
absent, the JPA module keeps the per-test H2 default.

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

The library, the Java sample and the REST example each ship one declarative
Liquibase changelog and support all six `db-kind` values. Their test suites are
run against every one of those databases.

| db-kind | Typical local image | Licence / note | Automated coverage |
|---|---|---|---|
| `h2` | in-memory | EPL/MPL (H2) | CI every run (library + REST + sample); local script |
| `postgresql` | `postgres:16` | PostgreSQL licence (permissive) | CI every run (library + REST + sample); local script |
| `mariadb` | `mariadb:11` | GPLv2 (server image) | CI every run (library + REST + sample); local script |
| `mysql` | `mysql:8.4` | GPL (server image) | CI every run (library + REST + sample); local script |
| `mssql` | `mcr.microsoft.com/mssql/server:2022-latest` | Microsoft EULA (Developer image) | CI extended job (library + REST + sample); local script |
| `oracle` | `gvenzl/oracle-free:23-slim-faststart` | Oracle Free Use terms | CI extended job (library + REST + sample); local script |

Notes:

- All six db-kinds can be exercised locally with
  `SUITE=both DBS="h2 postgres mariadb mysql mssql oracle" ./scripts/test-all-dbs.sh`,
  which runs the library and REST suites against each selected database
  (`SUITE=lib` or `SUITE=rest` selects one). A Docker/Podman runtime is required
  for non-H2 databases.
- All modules support all six db-kinds with one declarative changelog each:
  `classpath:db/keyvaultdb/changelog.yaml` (library, `keyvaultdb_changelog`) and
  `classpath:db/changelog.yaml` (REST example, `DATABASECHANGELOG`). No
  per-dialect migration sets exist.
- The Kotlin sample still ships test-scope drivers for `h2`, `postgresql` and
  `mariadb` only.
- The CI split is: `db-tests` runs h2/postgresql/mariadb/mysql
  on every push/PR, and `db-tests-extended` runs mssql/oracle on every push/PR.
  Each job runs the library JPA and REST suites in one `SUITE=both` invocation
  against the same container, and the sample jobs (`key-vault-db-tests`,
  `key-vault-db-tests-extended`) cover the Java sample suite on the same
  databases.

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
