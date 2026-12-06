# key-vault-db-quarkus

Quarkus extension that wires the JPA-backed Key Vault DB into a Quarkus application. It exposes `KeyVaultDb` as a CDI bean, loads master keys from files, and applies the Liquibase schema at startup.

**JVM-only status.** The extension is currently supported and tested on the JVM only. Quarkus native-image mode is not supported or tested.

**Schema management.** The extension applies the Liquibase changelog unconditionally at startup through `KeyVaultSchemaBootstrap` (on `StartupEvent`, using the runtime datasource). There is no `none`/`validate`/`migrate` switch and no separate migration datasource or credentials yet. Safe, optional schema bootstrap is [roadmap item 2](../../docs/LIBRARY_ROADMAP.md#2-safe-and-optional-schema-bootstrap-high).

## What it provides

- A CDI `KeyVaultDb` bean backed by `JpaKeyVaultDb` (JPA/Hibernate, `EntityManager`).
- `FileKeyProvider` — loads the current (and optional previous) AES-256 master key from a file (32 raw bytes or base64 text decoding to 32 bytes).
- `KeyVaultDbConfig` — maps `quarkus.key-vault-db.*` configuration.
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
```

| Property | Required | Default | Meaning |
|---|---|---|---|
| `quarkus.key-vault-db.master-key-path` | yes | — | Current master key file (32 raw bytes or base64 of 32 bytes). Used for writes. |
| `quarkus.key-vault-db.previous-key-path` | no | empty | Previous key, only for rows whose `key_version = current-version - 1`. |
| `quarkus.key-vault-db.current-version` | no | `1` | Logical version written to new/updated rows. |
| `quarkus.key-vault-db.table-prefix` | no | `kv_` | Prefix of the physical table. Must match `^[A-Za-z_][A-Za-z0-9_]*$`. |
| `quarkus.key-vault-db.schema` | no | empty | Optional SQL schema (must already exist). Must match `^[A-Za-z_][A-Za-z0-9_]*$` when set. |

A missing, unreadable or wrongly sized key fails startup with the generic message `Master key unavailable` (no key material is logged).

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

- Liquibase manages the library schema with the **`keyvaultdb_changelog`** table for the default `kv_secret_sets` table; custom prefixes/schemas get a derived per-table changelog table.
- Changelog: `classpath:db/keyvaultdb/changelog.yaml`; the library ships one declarative changelog applied to six db-kinds (`h2`, `mariadb`, `mssql`, `mysql`, `oracle`, `postgresql`).
- The configured schema is **not** created by the library; create it beforehand if you set one.
- UUIDs are stored as `VARCHAR(36)`. The entity uses an optimistic `@Version` column.

## Notes

- The extension is transport-agnostic: it provides the Java `KeyVaultDb` API only (no REST, no auth).
- For a full REST example (JWT, audit, rotation, admin), see [`examples/key-vault-db-rest`](../../examples/key-vault-db-rest/).
- For a minimal consumer, see [`examples/key-vault-db-sample`](../../examples/key-vault-db-sample/) and [`examples/key-vault-db-sample-kotlin`](../../examples/key-vault-db-sample-kotlin/).
