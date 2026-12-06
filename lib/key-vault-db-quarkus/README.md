# key-vault-db-quarkus

Quarkus extension that wires the JPA-backed Key Vault DB into a Quarkus application. It exposes `KeyVaultDb` as a CDI bean, loads master keys from files, and applies or validates the Liquibase schema at startup.

**JVM-only status.** The extension is currently supported and tested on the JVM only. Quarkus native-image mode is not supported or tested.

**Schema management.** `quarkus.key-vault-db.schema-management` selects `none`, `validate` (default) or `migrate`. `none` performs no DDL, `validate` fails fast with a typed `SCHEMA` error when the changelog has unrun change sets, and `migrate` applies the changelog through `KeyVaultSchemaBootstrap` (on `StartupEvent`, using the runtime datasource). The default is `validate`; production deployments should normally use `none` or `validate` and apply the changelog out of band. `migrate` remains convenient for development and single-instance deployments. A separate migration datasource/credentials and pre-Hibernate ordering are not implemented yet ([roadmap item 2](../../docs/LIBRARY_ROADMAP.md#2-safe-and-optional-schema-bootstrap-high)).

## What it provides

- A CDI `KeyVaultDb` bean backed by `JpaKeyVaultDb` (JPA/Hibernate, `EntityManager`).
- `FileKeyProvider` — loads the current (and optional previous) AES-256 master key from a file (32 raw bytes or base64 text decoding to 32 bytes), rejects identical current/previous key material and exposes a non-secret SHA-256 fingerprint per version.
- `KeyVaultDbConfig` — maps `quarkus.key-vault-db.*` configuration, including the schema-management mode and migration lock/retry settings.
- Naming-strategy/schema bootstrap integration — applies the configured table prefix and schema.
- A Quarkus build step (`KeyVaultDbProcessor`) that registers the runtime beans for Arc/Jandex.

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
  <version>1.0.0-SNAPSHOT</version>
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

quarkus.key-vault-db.master-key-path=/secrets/master-key.bin
quarkus.key-vault-db.previous-key-path=/secrets/master-key-v1.bin
quarkus.key-vault-db.current-version=1

# Physical table: [schema.]<table-prefix>secret_sets
quarkus.key-vault-db.table-prefix=kv_
quarkus.key-vault-db.schema=

# Schema management: none | validate (default) | migrate.
# Production: use validate or none with an out-of-band migration.
quarkus.key-vault-db.schema-management=validate
quarkus.key-vault-db.migration-lock-wait-seconds=30
quarkus.key-vault-db.migration-attempts=3
```

| Property | Required | Default | Meaning |
|---|---|---|---|
| `quarkus.key-vault-db.master-key-path` | yes | — | Current master key file (32 raw bytes or base64 of 32 bytes). Used for writes. |
| `quarkus.key-vault-db.previous-key-path` | no | empty | Previous key, only for rows whose `key_version = current-version - 1`. Must differ from the current key. |
| `quarkus.key-vault-db.current-version` | no | `1` | Logical version written to new/updated rows. |
| `quarkus.key-vault-db.table-prefix` | no | `kv_` | Prefix of the physical table. Must match `^[A-Za-z_][A-Za-z0-9_]*$`. |
| `quarkus.key-vault-db.schema` | no | empty | Optional SQL schema (must already exist). Must match `^[A-Za-z_][A-Za-z0-9_]*$` when set. |
| `quarkus.key-vault-db.schema-management` | no | `validate` | `none`, `validate` or `migrate`. Any other value fails startup with `VALIDATION`. |
| `quarkus.key-vault-db.migration-lock-wait-seconds` | no | `30` | How long `migrate` waits for the Liquibase changelog lock. Liquibase stores this in whole minutes, so the value is rounded up (30 s waits one minute). |
| `quarkus.key-vault-db.migration-attempts` | no | `3` | Maximum attempts for a transient Liquibase failure, with a 1 s backoff between attempts. The final failure is a `TRANSIENT` error. |

A missing, unreadable or wrongly sized key fails startup with the generic message `Master key unavailable` (no key material is logged). If the current and previous key files contain identical material, startup fails with `current and previous master keys must differ`.

### Schema-management modes

- `none` — no DDL and no Liquibase lock. The schema must already exist and be current.
- `validate` (default) — opens the changelog, lists unrun change sets and fails startup with a `SCHEMA` error when any remain. It does not apply the key-vault change sets, though Liquibase may create its bookkeeping changelog/lock tables.
- `migrate` — applies the changelog with Liquibase. Transient Liquibase failures are retried up to `migration-attempts` with a short backoff; the final failure is `TRANSIENT`.

**DDL privileges.** Only `migrate` needs DDL rights on the runtime datasource, because migration still uses that connection. With `none` or `validate`, the runtime database user does not need DDL privileges. The extension does not yet support a separate migration datasource or credentials.

**Startup ordering.** Schema management runs on `StartupEvent`, after Hibernate has initialized. It is not yet guaranteed to run before ORM validation; run the changelog out of band (with `none`/`validate`) in production if that ordering matters.

### Key fingerprints

`FileKeyProvider` logs one INFO line at startup with the current (and, when configured, previous) key version and a non-secret fingerprint: the first 16 hex characters of SHA-256 over the raw key bytes. The fingerprint can be compared with a key inventory; the key itself is never logged. `KeyProvider.fingerprint(version)` exposes the same value to application code and returns empty for an unknown version.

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
List<SecretSetInfo> sets = db.listSets(ownerId); // metadata only
db.deleteSet(ownerId, setId);
```

## Database & migrations

- Liquibase manages the library schema with the **`keyvaultdb_changelog`** table for the default `kv_secret_sets` table; custom prefixes/schemas get a derived per-table changelog table. The changelog is applied only in `migrate` mode and checked in `validate` mode.
- Changelog: `classpath:db/keyvaultdb/changelog.yaml`; the library ships one declarative changelog applied to six db-kinds (`h2`, `mariadb`, `mssql`, `mysql`, `oracle`, `postgresql`).
- The configured schema is **not** created by the library, even with `migrate`; create it beforehand if you set one.
- UUIDs are stored as `VARCHAR(36)`. The entity uses an optimistic `@Version` column.

## Notes

- The extension is transport-agnostic: it provides the Java `KeyVaultDb` API only (no REST, no auth).
- For a full REST example (JWT, audit, rotation, admin), see [`examples/key-vault-db-rest`](../../examples/key-vault-db-rest/).
- For a minimal consumer, see [`examples/key-vault-db-sample`](../../examples/key-vault-db-sample/) and [`examples/key-vault-db-sample-kotlin`](../../examples/key-vault-db-sample-kotlin/).
