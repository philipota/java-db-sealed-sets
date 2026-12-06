package com.dbsealedsets.keyvaultdb;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Public API of the Key Vault DB extension.
 *
 * <p>Each row is one secret set identified by its {@code setId}. An owner may have
 * many sets; the owner id is part of the AEAD associated data, so a set created for
 * one owner cannot be decrypted in the context of another owner.
 */
public interface KeyVaultDb {

    /** Creates a new set and returns its UUIDv7 identifier. */
    UUID createSet(UUID ownerId, String name, Map<String, String> secrets);

    /** Reads a set. Fails with {@link KeyVaultDbException} when owner or id do not match. */
    Map<String, String> readSet(UUID ownerId, UUID setId);

    /** Replaces the full content of an existing set (and re-encrypts it with the current key). */
    void updateSet(UUID ownerId, UUID setId, Map<String, String> secrets);

    /** Inserts or replaces a single entry of an existing set. */
    void updateEntry(UUID ownerId, UUID setId, String key, String value);

    /** Removes a single entry of an existing set; a missing entry is a no-op. */
    void deleteEntry(UUID ownerId, UUID setId, String key);

    /** Deletes a set owned by {@code ownerId}. */
    void deleteSet(UUID ownerId, UUID setId);

    /** Lists metadata (never secrets) of the sets owned by {@code ownerId}. */
    List<SecretSetInfo> listSets(UUID ownerId);

    /** Counts the sets owned by {@code ownerId}. */
    long countSets(UUID ownerId);
}
