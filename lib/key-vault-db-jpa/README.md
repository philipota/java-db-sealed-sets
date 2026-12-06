# key-vault-db-jpa

JPA/Hibernate implementation of the `key-vault-db-core` API. It stores each secret set as one row, encrypts the value map with Google Tink AES-256-GCM, and relies on Liquibase migrations for the database schema.

## What it contains

| Type | Role |
|---|---|
| `JpaKeyVaultDb` | `@ApplicationScoped` implementation of `KeyVaultDb` backed by an `EntityManager`. |
| `SecretSetEntity` | JPA entity mapped to the configured table (`kv_secret_sets` by default). |
| `SecretCodec` | Versioned binary encoding of the `Map<String,String>` payload and the AAD construction. |
| `KeyVaultValidation` | Package-private input validation shared by the implementation and the codec. |
| `KeyVaultNamingStrategy` | Hibernate physical naming strategy that applies the configured table prefix/schema and delegates every other name to the application strategy. |
| `KeyVaultSchemaMigrator` | Applies the Liquibase changelog for the selected table and schema. |

## How it works

- **Encryption**: Tink `Aead` (AES-256-GCM). The AAD is a length-prefixed frame (`KVDB-AAD-2`, owner UUID, set UUID, name length + UTF-8 name, key version), so ciphertext is bound to one owner, set, name and key version.
- **Encoding**: `SecretCodec` uses an explicit versioned format (`0x4B564431`, format version 1, entry count, then length-prefixed UTF-8 keys/values and a presence byte). It validates every limit before writing, never allocates from an untrusted length, and rejects anything without the magic and format version 1 as `UNREADABLE`.
- **Persistence**: plain JPA (`EntityManager`, JPQL). No manual `CREATE TABLE` / `SELECT` / `UPDATE` SQL in the Java code.
- **Owner scoping**: reads and writes use `id + ownerId` predicates applied by the database. Writes take a pessimistic write lock with a bounded timeout on that owner-scoped query, so no lock is ever taken on another owner's row.
- **Atomic key selection**: each write captures one `(keyVersion, Aead, fingerprint)` snapshot and uses it for the stored `key_version`, the encryption, and the stored `key_fingerprint`, so a concurrent key change cannot record a version that did not encrypt the row.
- **Concurrency and errors**: JPA `OptimisticLockException` (also nested in a `PersistenceException`) maps to `CONFLICT`; other persistence failures map to `TRANSIENT`; decode/decrypt failures map to `UNREADABLE`; a stored fingerprint that differs from the configured key maps to `KEY_MISMATCH`; missing key versions map to `KEY_VERSION_UNSUPPORTED`; all causes are preserved.
- **Transactions**: each public method is `@Transactional` with the default `REQUIRED` propagation. When a caller transaction is active the library joins it; otherwise the call starts and commits its own transaction. The library does not force a new transaction per operation, so several calls can be grouped atomically by the caller (and an outer rollback rolls them back).
- **Key versions**: the row stores `key_version` and `key_fingerprint`; reads resolve the matching key through `KeyProvider` (current or previous) and reject a fingerprint mismatch. `rotateSet` re-encrypts one set atomically; `rotateOwnerSets` sweeps all outdated sets in one transaction, flushing and detaching only the rows it rotated (it never clears the caller's persistence context) and skipping rows deleted mid-sweep; `countSetsNeedingRotation` counts without loading blobs.
- **Listing**: `listSets` uses a bounded metadata projection (`id`, `name`, `keyVersion`, `createdAt`, `updatedAt`) ordered newest first and never selects `encrypted_blob`; each page is limited to `KeyVaultLimits.MAX_PAGE_SIZE` and there is no unbounded overload.

## Database schema and Liquibase

The changelog is `db/keyvaultdb/changelog.yaml` and is applied with the **`keyvaultdb_changelog`** table for the default `kv_secret_sets` table (separate from the REST app's own Liquibase history table). A custom table prefix/schema gets a derived per-table changelog table so multiple physical tables can coexist in one schema. Change set `3-owner-created-index` replaces the owner index with a composite `(owner_id, created_at)` index for owner-scoped listings and rotation; change set `4-key-fingerprint` adds the nullable `key_fingerprint varchar(64)` row-level key identity column.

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

The module has **45** tests per database: 18 in `JpaKeyVaultDbTest` (running with Liquibase migrations, including validation, byte-based names, paging, rotation, AAD metadata binding and key fingerprints), 3 in `JpaKeyVaultDbConcurrencyTest` (competing writers and a writer racing a rotator), 7 in `SecretCodecTest` (versioned format plus malformed payloads), 3 in `PersistenceErrorTranslationTest`, 7 in `KeyVaultSchemaMigratorTest` (schema preflight, held and stale changelog locks), 6 in `KeyVaultNamingStrategyTest` (prefix/schema mapping, delegate composition and no-arg resolution), and 1 in `ChangelogNamingTest` (portable identifier validation for the changelog). The full suite runs against all six supported databases.
