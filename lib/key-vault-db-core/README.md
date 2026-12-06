# key-vault-db-core

Pure Java API for the Key Vault DB library. This module has **no Quarkus, no JPA, no JDBC and no Liquibase** dependency. Its only compile dependency is Google Tink (the `Aead` type exposed by `KeyProvider`). It defines the contract that the other modules implement.

## What it contains

| Type | Role |
|---|---|
| `KeyVaultDb` | The main interface: create/read/update/delete/list/count encrypted secret sets, plus key rotation and paged listing. |
| `SecretSetInfo` | Metadata record returned by `listSets` (`id`, `name`, `keyVersion`, `createdAt`, `updatedAt`) — never the ciphertext. |
| `KeyProvider` | Supplies the current and previous Tink `Aead` instances and resolves a key by version. |
| `KeyVaultTableName` | Validates and builds the physical table/index name from a prefix, an optional schema and a database kind. |
| `KeyVaultDbException` | Runtime exception used by the library for stable, non-sensitive error messages. |
| `KeyVaultErrorCode` | Stable error classification: `NOT_FOUND_OR_DENIED`, `KEY_VERSION_UNSUPPORTED`, `UNREADABLE`, `VALIDATION`, `CONFLICT`, `TRANSIENT`, `INTERNAL`. |
| `KeyVaultLimits` | Public hard limits (name/key/value size, entry count, plaintext size, page size, lock timeout). |
| `UuidV7` | Generates UUIDv7 identifiers for new sets. |

## API

```java
public interface KeyVaultDb {
    UUID createSet(UUID ownerId, String name, Map<String, String> secrets);
    Map<String, String> readSet(UUID ownerId, UUID setId);
    void updateSet(UUID ownerId, UUID setId, Map<String, String> secrets);
    void updateEntry(UUID ownerId, UUID setId, String key, String value);
    void deleteEntry(UUID ownerId, UUID setId, String key); // missing entry is a no-op
    void deleteSet(UUID ownerId, UUID setId);
    List<SecretSetInfo> listSets(UUID ownerId);             // metadata only, newest first
    List<SecretSetInfo> listSets(UUID ownerId, int offset, int limit); // paged, metadata only
    long countSets(UUID ownerId);
    int rotateSet(UUID ownerId, UUID setId);                // 1 = re-encrypted, 0 = current
    int rotateOwnerSets(UUID ownerId);                     // one transaction
    long countSetsNeedingRotation(UUID ownerId);
}
```

All public methods are `@Transactional` with `REQUIRED` propagation in the JPA implementation: the library joins an active caller transaction and never forces a new one.

## Security model (contract)

- A secret set is bound to an owner: implementations encrypt/decrypt with AAD derived from `ownerId`, `setId`, `name` and `keyVersion`, so a row cannot be read under another owner, set, name or key version.
- `readSet` / mutations fail with a stable "not found or access denied" style error (`NOT_FOUND_OR_DENIED`) when the set does not belong to the owner.
- `listSets` returns metadata only, never secrets; the paged overload is bounded by `KeyVaultLimits.MAX_PAGE_SIZE`.
- `null`/blank names and keys, and `null` owner/set ids, fail with `VALIDATION`; `null` values are allowed.
- Names are limited to `MAX_NAME_BYTES` (255) UTF-8 bytes, matching the physical column.
- Limits in `KeyVaultLimits` are enforced before anything is persisted.
- `readSet` returns an unmodifiable map.
- Exception messages are generic. Causes may retain infrastructure details for local logging and must not be shown to end users.

## Build & tests

```bash
./mvnw -f lib/key-vault-db-core/pom.xml clean test
```

The module has **7** unit tests (`KeyVaultTableNameTest`) covering table-name validation, db-kind rejection and identifier rules.
