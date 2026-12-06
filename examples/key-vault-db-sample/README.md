> **POC skeleton** — demonstration only, not a production application. See [LIMITES.md](../../LIMITES.md) ("Examples — non-goals").

# Key Vault DB — sample application

Small standalone Quarkus application that consumes the reusable library
([`lib/key-vault-db-core`](../../lib/key-vault-db-core/), [`lib/key-vault-db-jpa`](../../lib/key-vault-db-jpa/),
[`lib/key-vault-db-quarkus`](../../lib/key-vault-db-quarkus/)). It serves as a living integration test:
it injects `KeyVaultDb`, uses an in-memory H2 database by default and verifies the CRUD
of encrypted secret sets, isolation between owners and concurrency. The same
suite can run on PostgreSQL, MariaDB, MySQL, MSSQL and Oracle via system properties (see below).

## Prerequisites

First install the library modules into the local Maven repository:

```sh
./mvnw -f lib/pom.xml clean install -DskipTests
```

## Build and tests

```sh
./mvnw -f examples/key-vault-db-sample/pom.xml clean test
```

By default the whole suite runs on in-memory H2: no container is required.
The library uses JPA/Hibernate with Liquibase migrations and creates the configured
table (`kv_secret_sets` by default) at startup.

The POM is deliberately standalone: it does not inherit from the library parent and
depends on `com.dbsealedsets:keyvaultdb:1.0.0-SNAPSHOT` (resolved from the local
repository). It imports the Quarkus 3.15.3 BOM and sets the plugin versions itself
(compiler 3.13.0, surefire 3.2.5, resources 3.3.1, quarkus-maven-plugin 3.15.3,
antrun 3.1.0).

### PostgreSQL and MariaDB

The `quarkus-jdbc-postgresql` and `quarkus-jdbc-mariadb` drivers are declared in `test`
scope: they are not part of the application's runtime classpath, but they allow
overriding `quarkus.datasource.*` for the test suite. System properties
(`-D`) take precedence over `application.properties`.

```sh
# PostgreSQL 16
docker run --rm -d --name kvdb-postgres \
  -e POSTGRES_USER=secrets -e POSTGRES_PASSWORD=secrets -e POSTGRES_DB=secrets \
  -p 5432:5432 postgres:16
./mvnw -f examples/key-vault-db-sample/pom.xml clean test \
  -Dquarkus.datasource.db-kind=postgresql \
  -Dquarkus.datasource.jdbc.url=jdbc:postgresql://localhost:5432/secrets \
  -Dquarkus.datasource.username=secrets \
  -Dquarkus.datasource.password=secrets

# MariaDB 11
docker run --rm -d --name kvdb-mariadb \
  -e MARIADB_USER=secrets -e MARIADB_PASSWORD=secrets \
  -e MARIADB_DATABASE=secrets -e MARIADB_ROOT_PASSWORD=root \
  -p 3306:3306 mariadb:11
./mvnw -f examples/key-vault-db-sample/pom.xml clean test \
  -Dquarkus.datasource.db-kind=mariadb \
  -Dquarkus.datasource.jdbc.url=jdbc:mariadb://localhost:3306/secrets \
  -Dquarkus.datasource.username=secrets \
  -Dquarkus.datasource.password=secrets
```

UUIDs are stored as `VARCHAR(36)` text across all supported databases.

Without Docker/Podman, only the H2 tests can be run locally. The CI runs the supported matrix; see the root `docs/TESTING.md` for the exact database/CI coverage.

## The tests

The suite contains 14 tests:

| Test | What it proves |
| --- | --- |
| `createsAndReadsEncryptedSet` | Creation with a UUIDv7 id, decrypted read, `listSets` metadata (name, version 1, timestamps). |
| `anotherOwnerCannotReadOrModify` | Another owner can neither read, modify nor delete; its `listSets` is empty and the owner still reads the value. |
| `updatesEntriesAndWholeSet` | Entry upsert, deletion of an absent entry without error, full replacement of the set. |
| `concurrentEntryUpdatesDoNotLoseChanges` | 5 simultaneous writers each add an entry; all survive (optimistic `version` lock + retries). |
| `deletesSet` | Deletion then failing read and empty list. |
| `applicationCodeCanInjectTheApi` | An application bean can inject `KeyVaultDb` and use it. |
| `createsConfiguredTableWithPortableColumnTypes` | The `kv_secret_sets` table exists, `id`/`owner_id` are text columns and the schema columns are present. |
| `storesDataInTheConfiguredPrefixedTable` | A `@TestProfile` with `table-prefix=demo_` writes to `demo_secret_sets` and not to the default table. |
| `KeyVaultTableNameTest` (6 unit tests) | Construction and validation of table names: default/custom prefix, qualified schema, empty/null schema, rejection of forbidden characters and overly long identifiers. |

## Files

```text
src/main/java/com/dbsealedsets/keyvaultdb/it/KeyVaultDbItApp.java   minimal API consumer
src/main/resources/application.properties                           H2, prefix/schema and filtered key paths
src/test/java/com/dbsealedsets/keyvaultdb/it/KeyVaultDbTest.java    @QuarkusTest tests
src/test/java/com/dbsealedsets/keyvaultdb/it/KeyVaultDbPrefixTest.java  custom prefix test
src/test/java/com/dbsealedsets/keyvaultdb/it/PrefixTestProfile.java     Quarkus profile for the demo_ prefix
src/test/java/com/dbsealedsets/keyvaultdb/it/KeyVaultTableNameTest.java table name unit tests
src/test/resources/junit-platform.properties                        JUnit timeout 120 s
```

Two test AES-256 keys are generated in `target/` by the antrun plugin at the
`process-test-resources` phase. They are never committed to version control. The POM
also sets `forkedProcessTimeoutInSeconds=300` so that Surefire does not block
indefinitely.

## Limits

This sample is not a production application: no REST, no persistent database, no key
rotation, no authentication. Locally it runs H2 without a container; PostgreSQL and
MariaDB require a reachable database (Docker/Podman or an existing server) and are
systematically run in CI. See the [library READMEs](../../lib/key-vault-db-quarkus/README.md) for the API and its limits.
