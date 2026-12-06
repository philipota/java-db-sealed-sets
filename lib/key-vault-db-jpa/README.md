# key-vault-db-jpa

JPA/Hibernate implementation of the `key-vault-db-core` API. It stores each secret set as one row, encrypts the value map with Google Tink AES-256-GCM, and relies on Liquibase migrations for the database schema.

## What it contains

| Type | Role |
|---|---|
| `JpaKeyVaultDb` | `@ApplicationScoped` implementation of `KeyVaultDb` backed by an `EntityManager`. |
| `SecretSetEntity` | JPA entity mapped to the configured table (`kv_secret_sets` by default). |
| `SecretCodec` | Stable binary encoding of the `Map<String,String>` payload and AAD construction. |
| `KeyVaultNamingStrategy` | Hibernate physical naming strategy that applies the configured table prefix/schema. |
| `KeyVaultSchemaMigrator` | Applies the Liquibase changelog for the selected table and schema. |

## How it works

- **Encryption**: Tink `Aead` (AES-256-GCM). The AAD is derived from `ownerId + ":" + setId`, so ciphertext is bound to one owner and one set.
- **Persistence**: plain JPA (`EntityManager`, JPQL). No manual `CREATE TABLE` / `SELECT` / `UPDATE` SQL in the Java code.
- **Concurrency**: writes load the row with a pessimistic write lock and the entity uses `@Version` for optimistic locking.
- **Transactions**: each public method is `@Transactional` with the default `REQUIRED` propagation. When a caller transaction is active the library joins it; otherwise the call starts and commits its own transaction. The library does not force a new transaction per operation, so several calls can be grouped atomically by the caller (and an outer rollback rolls them back).
- **Key versions**: the row stores `key_version`; reads resolve the matching key through `KeyProvider` (current or previous). An unsupported version fails with a stable error.

## Database schema and Liquibase

The changelog is `db/keyvaultdb/changelog.yaml` and is applied with the **`keyvaultdb_changelog`** table for the default `kv_secret_sets` table (separate from the REST app's own Liquibase history table). A custom table prefix/schema gets a derived per-table changelog table so multiple physical tables can coexist in one schema.

Supported db-kinds (6):

| db-kind | Notes |
|---|---|
| `h2` | in-memory / local dev and tests |
| `postgresql` | |
| `mariadb` | |
| `mysql` | |
| `mssql` | |
| `oracle` | |

The physical table name is `[schema.]<table-prefix>secret_sets` (validated by `KeyVaultTableName` from core). UUIDs are stored as `VARCHAR(36)`.

## Build & tests

```bash
./mvnw -f lib/key-vault-db-jpa/pom.xml clean test
```

The module has **7** tests: 6 in `JpaKeyVaultDbTest` (running against H2 with Liquibase migrations) and 1 in `ChangelogNamingTest` (portable identifier validation for the changelog).
