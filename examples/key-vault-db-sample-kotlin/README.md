> **POC skeleton** — demonstration only, not a production application. See [LIMITES.md](../../LIMITES.md) ("Examples — non-goals").

# Key Vault DB — Kotlin sample application

Small standalone Quarkus **Kotlin** application that consumes the Java library
([`lib/key-vault-db-core`](../../lib/key-vault-db-core/), [`lib/key-vault-db-jpa`](../../lib/key-vault-db-jpa/),
[`lib/key-vault-db-quarkus`](../../lib/key-vault-db-quarkus/)). It mirrors the Java sample and
shows idiomatic Kotlin usage of the `KeyVaultDb` public API: it injects
`KeyVaultDb`, uses an in-memory H2 database by default and verifies the CRUD of
encrypted secret sets, isolation between owners and concurrency. The same suite
can run on PostgreSQL and MariaDB via system properties.

## Prerequisites

First install the library modules into the local Maven repository:

```sh
./mvnw -f lib/pom.xml clean install -DskipTests
```

## Build and tests

```sh
./mvnw -f examples/key-vault-db-sample-kotlin/pom.xml clean test
```

By default the whole suite runs on in-memory H2: no container is required.
The library uses JPA/Hibernate with Liquibase migrations and creates the configured
table (`kv_secret_sets` by default) at startup. The suite contains **14 tests**.

The POM is deliberately standalone: it does not inherit from the library parent and
depends on `com.dbsealedsets:keyvaultdb:1.0.0-SNAPSHOT` (resolved from the local
repository). It imports the Quarkus 3.15.3 BOM and uses the Kotlin Maven plugin.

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
./mvnw -f examples/key-vault-db-sample-kotlin/pom.xml clean test \
  -Dquarkus.datasource.db-kind=postgresql \
  -Dquarkus.datasource.jdbc.url=jdbc:postgresql://localhost:5432/secrets \
  -Dquarkus.datasource.username=secrets \
  -Dquarkus.datasource.password=secrets

# MariaDB 11
docker run --rm -d --name kvdb-mariadb \
  -e MARIADB_USER=secrets -e MARIADB_PASSWORD=secrets \
  -e MARIADB_DATABASE=secrets -e MARIADB_ROOT_PASSWORD=root \
  -p 3306:3306 mariadb:11
./mvnw -f examples/key-vault-db-sample-kotlin/pom.xml clean test \
  -Dquarkus.datasource.db-kind=mariadb \
  -Dquarkus.datasource.jdbc.url=jdbc:mariadb://localhost:3306/secrets \
  -Dquarkus.datasource.username=secrets \
  -Dquarkus.datasource.password=secrets
```
