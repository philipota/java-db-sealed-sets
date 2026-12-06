# key-vault-db-quarkus

Quarkus extension that wires the JPA-backed Key Vault DB into a Quarkus application. It exposes `KeyVaultDb` as a CDI bean, loads master keys from files, and applies or validates the Liquibase schema at runtime init, before Hibernate ORM starts.

**JVM-only status.** The extension is supported and tested on the JVM only. Native image is neither supported nor tested: no native build or native test is part of CI.

**Schema management.** `quarkus.key-vault-db.schema-management` selects `none`, `validate` (default) or `migrate`. `none` performs no DDL, `validate` fails fast with a typed `SCHEMA` error when the changelog has unrun change sets, and `migrate` applies the changelog through `KeyVaultSchemaRecorder` (at runtime init, using the runtime datasource). The recorder runs **before Hibernate ORM initialises its persistence units**, so a fresh database can be migrated and then validated with `quarkus.hibernate-orm.database.generation=validate`. The default is `validate`; production deployments should normally use `none` or `validate` and apply the changelog out of band. `migrate` remains convenient for development and single-instance deployments. A separate least-privilege migration datasource can be selected with `quarkus.key-vault-db.migration-datasource=<name>`; it must point at the same physical database and use the same database engine as the runtime datasource. When a schema is configured, `validate` and `migrate` preflight it and fail with a typed `SCHEMA` error if it does not exist; the library never creates schemas. A held changelog lock is waited on and surfaces as `TRANSIENT` on timeout; a lock older than `migration-lock-stale-seconds` (default `0`, disabled) is force-released before migrating. Held and stale lock handling is covered on all six databases; operator-run recovery remains a documented procedure ([roadmap item 2](../../docs/LIBRARY_ROADMAP.md#2-safe-and-optional-schema-bootstrap-high)).

## What it provides

- A CDI `KeyVaultDb` bean backed by `JpaKeyVaultDb` (JPA/Hibernate, `EntityManager`).
- `FileKeyProvider` — loads the current (and optional previous) AES-256 master key from a file (32 raw bytes or base64 text decoding to 32 bytes), rejects identical current/previous key material and exposes a non-secret full SHA-256 fingerprint per version.
- `KeyVaultDbConfig` — maps the runtime `quarkus.key-vault-db.*` configuration (master keys, schema-management mode and migration lock/retry settings).
- `KeyVaultDbBuildTimeConfig` — maps the build-time-fixed `quarkus.key-vault-db.table-prefix` and `.schema`.
- Naming-strategy/schema integration — composes with the application's physical naming strategy and applies the configured table prefix and real schema identifier.
- A Quarkus build step (`KeyVaultDbProcessor`) that registers the runtime beans for Arc/Jandex.
- `KeyVaultSchemaRecorder` — a `@Recorder` invoked at `RUNTIME_INIT` that resolves the default (or the configured named migration) `AgroalDataSource` and applies or validates the changelog before Hibernate ORM starts.

The runtime depends on `quarkus-arc`, `quarkus-agroal`, `quarkus-hibernate-orm`, the JPA module (Liquibase) and the core module (Tink). **The JDBC driver is the consuming application's responsibility** (for example `quarkus-jdbc-postgresql`).

## Installation

Build the library modules:

```bash
./mvnw -f lib/pom.xml clean install
```

Then depend on the runtime extension (Quarkus pulls the deployment module automatically):

```xml
<dependency>
  <groupId>com.dbsealedsets</groupId>
  <artifactId>keyvaultdb</artifactId>
  <version>1.0.0</version>
</dependency>
<!-- choose your JDBC driver -->
<dependency>
  <groupId>io.quarkus</groupId>
  <artifactId>quarkus-jdbc-postgresql</artifactId>
</dependency>
```

## Configuration

```properties
quarkus.datasource.db-kind=postgresql
quarkus.datasource.jdbc.url=jdbc:postgresql://localhost:5432/mydb
quarkus.datasource.username=...
quarkus.datasource.password=...

# Optional: a least-privilege DDL datasource used only for schema management.
# It must point at the same physical database and engine as the datasource above.
quarkus.datasource.migration.db-kind=postgresql
quarkus.datasource.migration.jdbc.url=jdbc:postgresql://localhost:5432/mydb
quarkus.datasource.migration.username=...
quarkus.datasource.migration.password=...
quarkus.key-vault-db.migration-datasource=migration

quarkus.key-vault-db.master-key-path=/secrets/master-key.bin
quarkus.key-vault-db.previous-key-path=/secrets/master-key-v1.bin
quarkus.key-vault-db.current-version=1

# Physical table: [schema.]<table-prefix>secret_sets
# table-prefix and schema are FIXED AT BUILD TIME.
quarkus.key-vault-db.table-prefix=kv_
quarkus.key-vault-db.schema=

# Schema management: none | validate (default) | migrate.
# Production: use validate or none with an out-of-band migration.
quarkus.key-vault-db.schema-management=validate
quarkus.key-vault-db.migration-lock-wait-seconds=30
quarkus.key-vault-db.migration-attempts=3
# 0 = never force-release a held Liquibase lock; >0 releases one older than N seconds.
quarkus.key-vault-db.migration-lock-stale-seconds=0
```

| Property | Required | Default | Meaning |
|---|---|---|---|
| `quarkus.key-vault-db.master-key-path` | yes | — | Current master key file (32 raw bytes or base64 of 32 bytes). Used for writes. |
| `quarkus.key-vault-db.previous-key-path` | no | empty | Previous key, only for rows whose `key_version = current-version - 1`. Must differ from the current key. |
| `quarkus.key-vault-db.current-version` | no | `1` | Logical version written to new/updated rows. |
| `quarkus.key-vault-db.table-prefix` | no | `kv_` | Prefix of the physical table. Must match `^[A-Za-z_][A-Za-z0-9_]*$`. **Fixed at build time**; changing it requires a rebuild. |
| `quarkus.key-vault-db.schema` | no | empty | Optional SQL schema (must already exist). Must match `^[A-Za-z_][A-Za-z0-9_]*$` when set. **Fixed at build time**; changing it requires a rebuild. |
| `quarkus.key-vault-db.schema-management` | no | `validate` | `none`, `validate` or `migrate`. Any other value fails startup with `VALIDATION`. |
| `quarkus.key-vault-db.migration-datasource` | no | empty | Name of an optional named Quarkus datasource used only for schema management (`validate`/`migrate`). Absent means the default datasource. The named datasource must point at the same physical database and use the same database engine as the runtime datasource; the runtime datasource's `db-kind` is used for table naming. |
| `quarkus.key-vault-db.migration-lock-wait-seconds` | no | `30` | How long `migrate` waits for the Liquibase changelog lock. Liquibase stores this in whole minutes, so the value is rounded up (30 s waits one minute). |
| `quarkus.key-vault-db.migration-attempts` | no | `3` | Maximum attempts for a transient Liquibase failure, with a 1 s backoff between attempts. The final failure is a `TRANSIENT` error. |
| `quarkus.key-vault-db.migration-lock-stale-seconds` | no | `0` | Age in seconds after which a held Liquibase changelog lock is force-released before migrating. `0` (default) never force-releases a lock; a younger lock is waited on and a timeout becomes `TRANSIENT`. |

A missing, unreadable or wrongly sized key fails startup with the generic message `Master key unavailable` (no key material is logged). If the current and previous key files contain identical material, startup fails with `current and previous master keys must differ`.

### Build-time-fixed prefix and schema

`quarkus.key-vault-db.table-prefix` and `quarkus.key-vault-db.schema` are `BUILD_AND_RUN_TIME_FIXED`. The physical table and schema are baked into Hibernate metadata during static initialization, so the build and the runtime must agree. Changing either value requires a rebuild; a runtime-only override would leave Hibernate and the Liquibase migrator targeting different tables. The extension validates both values when it creates the `KeyVaultTableName` bean.

### Naming strategy delegation

The extension contributes `KeyVaultNamingStrategy` for the default persistence unit, but it **composes with, rather than replaces**, an application physical naming strategy:

- It resolves the application strategy from `quarkus.hibernate-orm.physical-naming-strategy`, falling back to the `hibernate.physical_naming_strategy` system property and then to Hibernate's `PhysicalNamingStrategyStandardImpl`.
- Only the logical key-vault table (`secret_sets`) is rewritten to `<table-prefix>secret_sets`; every other table, column, sequence, catalog and (when no schema is configured) schema name is passed to the application strategy unchanged.
- A configured schema is applied through `toPhysicalSchemaName` as a real schema identifier. It is no longer folded into the table name as `schema.table`.
- A configured strategy class that cannot be instantiated with a no-arg constructor fails startup with a clear `IllegalStateException`; there is no silent fallback. A strategy that is itself a `KeyVaultNamingStrategy` is rejected to prevent recursion.

A physical naming strategy configured **only in `persistence.xml`** is not visible to this resolver, because Quarkus/Hibernate static initialization does not expose it through MicroProfile Config. Configure it with `quarkus.hibernate-orm.physical-naming-strategy` if you need the key-vault strategy to delegate to it.

### Schema-management modes

- `none` — no DDL and no Liquibase lock. The schema must already exist and be current.
- `validate` (default) — opens the changelog, lists unrun change sets and fails startup with a `SCHEMA` error when any remain. It does not apply the key-vault change sets, though Liquibase may create its bookkeeping changelog/lock tables.
- `migrate` — applies the changelog with Liquibase. Transient Liquibase failures are retried up to `migration-attempts` with a short backoff; the final failure is `TRANSIENT`. A held changelog lock is waited on, or force-released when it is older than `migration-lock-stale-seconds` (default off).

**Schema preflight.** When `quarkus.key-vault-db.schema` is non-empty, both `validate` and `migrate` first check that the schema exists on the connection (`DatabaseMetaData.getSchemas()`, compared case-insensitively because unquoted identifiers fold to upper case on H2/Oracle and lower case elsewhere). A missing schema fails startup with a typed `SCHEMA` error: `configured schema does not exist: <schema>`. The library never creates the schema; create it out of band with the deployment's DDL role.

**DDL privileges and the least-privilege pattern.** Only `migrate` applies DDL. By default it uses the runtime datasource, so the runtime user needs DDL rights in that mode. Configure a separate named datasource for migration to keep the application user DDL-free:

1. Create a dedicated database role that owns (or has `CREATE`/`ALTER` on) the key-vault schema.
2. Map it to a named Quarkus datasource, for example `quarkus.datasource.migration.*`.
3. Set `quarkus.key-vault-db.migration-datasource=migration`.

The recorder resolves that datasource with the `io.quarkus.agroal.DataSource` qualifier and uses it only for Liquibase; Hibernate and all reads/writes continue to use the runtime datasource. A missing named bean fails startup with `VALIDATION` and `migration datasource not found: <name>`. The named datasource must target the **same physical database and engine** as the runtime datasource: the library derives the physical table and `db-kind` from the runtime datasource, and Hibernate validates the table through the runtime one. Pointing the two datasources at different databases (or different engines) leaves the runtime database unmigrated and is not supported.

**Startup ordering.** Schema management now runs before Hibernate ORM initialises, so `quarkus.hibernate-orm.database.generation=validate` works against a fresh database.

`KeyVaultDbProcessor` records `KeyVaultSchemaRecorder.manageSchema` at `RUNTIME_INIT`, consumes `BeanContainerBuildItem` (the Arc container and datasource bean are ready) and produces `JdbcDataSourceSchemaReadyBuildItem`. Hibernate ORM's `startPersistenceUnits` build step consumes every `JdbcDataSourceSchemaReadyBuildItem`, so Quarkus orders it after the migration. This is the same mechanism Quarkus uses for Flyway and Liquibase:

- Flyway: `FlywayProcessor.startActions` (`@Record(RUNTIME_INIT)`, `@Consume(BeanContainerBuildItem.class)`) produces `JdbcDataSourceSchemaReadyBuildItem`.
- Liquibase: `LiquibaseProcessor.startLiquibase` uses the same annotations and build item.
- Hibernate ORM 3.15.3: `HibernateOrmProcessor.startPersistenceUnits` declares `List<JdbcDataSourceSchemaReadyBuildItem>` and starts the persistence units.

The examples use `schema-management=migrate` together with `generation=validate`; they would fail at startup with a missing-table validation error if the ordering regressed. The recorder logs exactly one line with the mode, physical table and datasource (`Key Vault DB schema management=migrate table=kv_secret_sets datasource=default`, or `datasource=migration` for the named datasource); it never logs key material or SQL. Failures surface as `KeyVaultDbException`: `SCHEMA` for an out-of-date or missing configured schema, `VALIDATION` when the named migration datasource bean is missing, and `TRANSIENT` when default datasource resolution or migration fails.

### Key fingerprints

`FileKeyProvider` logs one INFO line at startup with the current (and, when configured, previous) key version and a non-secret fingerprint: the full 64-character SHA-256 hex digest over the raw key bytes. The fingerprint can be compared with a key inventory; the key itself is never logged. `KeyProvider.fingerprint(version)` exposes the same value to application code and returns empty for an unknown version or for providers that do not track key identity.

Each write and rotation stores the fingerprint of the key version used in the row's `key_fingerprint` column (nullable `varchar(64)`). On read and rotation, when a row has a non-null fingerprint and the provider exposes one for the stored version, the library compares them. A difference means the configured key material for that version is not the key that wrote the row; the operation fails with the typed `KEY_MISMATCH` code. The REST example maps `KEY_MISMATCH` to HTTP 500 `internal` without exposing details. A null stored fingerprint (an older row or a provider without fingerprints) skips the check and keeps the row readable.

## Usage

```java
import com.dbsealedsets.keyvaultdb.KeyVaultDb;
import com.dbsealedsets.keyvaultdb.SecretSetInfo;
import jakarta.inject.Inject;
import java.util.Map;
import java.util.UUID;

@Inject KeyVaultDb db;

UUID setId = db.createSet(ownerId, "api-keys", Map.of("stripe", "sk_live_..."));
Map<String, String> secrets = db.readSet(ownerId, setId);
db.updateEntry(ownerId, setId, "stripe", "rotated");
List<SecretSetInfo> sets = db.listSets(ownerId, 0, 100); // one metadata page
db.deleteSet(ownerId, setId);
```

## Database & migrations

- Liquibase manages the library schema with the **`keyvaultdb_changelog`** table for the default `kv_secret_sets` table; custom prefixes/schemas get a derived per-table changelog table. The changelog is applied only in `migrate` mode and checked in `validate` mode.
- Changelog: `classpath:db/keyvaultdb/changelog.yaml`; the library ships one declarative changelog applied to six db-kinds (`h2`, `mariadb`, `mssql`, `mysql`, `oracle`, `postgresql`).
- The configured schema is **not** created by the library, even with `migrate`; create it beforehand if you set one. A schema preflight verifies it exists before any Liquibase work and fails with `SCHEMA` otherwise. `table-prefix`/`schema` are fixed at build time, so the migrator and Hibernate always target the same physical `[schema.]<prefix>secret_sets` table.
- UUIDs are stored as `VARCHAR(36)`. The entity uses an optimistic `@Version` column.

## Notes

- The extension is transport-agnostic: it provides the Java `KeyVaultDb` API only (no REST, no auth).
- For a full REST example (JWT, audit, rotation, admin), see [`examples/key-vault-db-rest`](../../examples/key-vault-db-rest/).
- For a minimal consumer, see [`examples/key-vault-db-sample`](../../examples/key-vault-db-sample/) and [`examples/key-vault-db-sample-kotlin`](../../examples/key-vault-db-sample-kotlin/).
