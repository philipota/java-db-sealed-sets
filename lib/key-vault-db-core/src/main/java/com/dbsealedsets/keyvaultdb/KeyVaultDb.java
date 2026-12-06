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
 *
 * <h2>Validation policy</h2>
 * <ul>
 *   <li>A {@code null} or blank set name raises
 *       {@link KeyVaultDbException} with {@link KeyVaultErrorCode#VALIDATION}.</li>
 *   <li>A {@code null} or blank entry key raises
 *       {@link KeyVaultDbException} with {@link KeyVaultErrorCode#VALIDATION}.</li>
 *   <li>A {@code null} entry value is allowed and is stored as an explicit
 *       {@code null} entry.</li>
 *   <li>A {@code null} owner id or set id raises
 *       {@link KeyVaultDbException} with {@link KeyVaultErrorCode#VALIDATION}.</li>
 *   <li>The limits in {@link KeyVaultLimits} are enforced (name byte size, key and
 *       value size, entry count, encoded plaintext size and page size).</li>
 * </ul>
 *
 * <h2>Transactions</h2>
 * <p>Implementations annotate every public method with
 * {@code @Transactional} using {@code REQUIRED} propagation: when the caller
 * already has a transaction the library joins it, and when none is active the
 * library starts and commits its own transaction. The library never suspends or
 * forces a new transaction, so several calls can be grouped atomically and an
 * outer rollback rolls them back.
 */
public interface KeyVaultDb {

    /**
     * Creates a new set and returns its UUIDv7 identifier.
     *
     * @param ownerId non-null owner; the owner becomes part of the AEAD AAD
     * @param name    non-null, non-blank name of at most
     *                {@link KeyVaultLimits#MAX_NAME_BYTES} UTF-8 bytes
     * @param secrets non-null map; keys must be non-null/non-blank and values may
     *                be {@code null}; the limits in {@link KeyVaultLimits} apply
     * @throws KeyVaultDbException with {@link KeyVaultErrorCode#VALIDATION} for
     *                             invalid input
     */
    UUID createSet(UUID ownerId, String name, Map<String, String> secrets);

    /**
     * Reads a set. Fails with {@link KeyVaultDbException} when owner or id do not
     * match.
     *
     * <p>The returned map is unmodifiable; its iteration order is the order in
     * which entries were serialised.
     */
    Map<String, String> readSet(UUID ownerId, UUID setId);

    /** Replaces the full content of an existing set (and re-encrypts it with the current key). */
    void updateSet(UUID ownerId, UUID setId, Map<String, String> secrets);

    /** Inserts or replaces a single entry of an existing set. */
    void updateEntry(UUID ownerId, UUID setId, String key, String value);

    /** Removes a single entry of an existing set; a missing entry is a no-op. */
    void deleteEntry(UUID ownerId, UUID setId, String key);

    /** Deletes a set owned by {@code ownerId}. */
    void deleteSet(UUID ownerId, UUID setId);

    /**
     * Lists metadata (never secrets) of every set owned by {@code ownerId},
     * ordered newest first.
     *
     * <p>This loads only metadata columns, but the result is unbounded. Owners
     * with many sets should use {@link #listSets(UUID, int, int)}.
     */
    List<SecretSetInfo> listSets(UUID ownerId);

    /**
     * Lists one page of set metadata (never secrets) for {@code ownerId},
     * ordered newest first (by creation time descending, then id descending).
     *
     * @param ownerId non-null owner id
     * @param offset  zero-based index of the first row; must be {@code >= 0}
     * @param limit   maximum number of rows; must be between 1 and
     *                {@link KeyVaultLimits#MAX_PAGE_SIZE}
     * @throws KeyVaultDbException with {@link KeyVaultErrorCode#VALIDATION} for
     *                             an invalid owner, offset or limit
     */
    List<SecretSetInfo> listSets(UUID ownerId, int offset, int limit);

    /** Counts the sets owned by {@code ownerId}. */
    long countSets(UUID ownerId);

    /**
     * Re-encrypts one set with the current key.
     *
     * <p>The row is locked (pessimistic write, bounded by
     * {@link KeyVaultLimits#DEFAULT_LOCK_TIMEOUT_MS}) and the stored ciphertext is
     * decrypted with the row's key version, then encrypted with the provider's
     * current key.
     *
     * @return {@code 1} when the set was re-encrypted, {@code 0} when it was
     *         already on the current key version
     * @throws KeyVaultDbException with {@link KeyVaultErrorCode#NOT_FOUND_OR_DENIED}
     *         when the set does not belong to the owner, or
     *         {@link KeyVaultErrorCode#KEY_VERSION_UNSUPPORTED} when the stored
     *         key version can no longer be resolved
     */
    int rotateSet(UUID ownerId, UUID setId);

    /**
     * Re-encrypts every set of {@code ownerId} whose key version is not the
     * current one.
     *
     * <p>The whole sweep runs in one transaction (the caller's transaction is
     * joined). Rows are locked one at a time. After each successfully rotated
     * row the library flushes and detaches exactly that row; it never calls
     * {@code clear()} and leaves every other managed entity in the caller's
     * persistence context untouched. A row deleted or moved to another owner
     * between the id query and the lock is skipped. If any remaining set cannot
     * be rotated, the transaction fails and no set is rotated. Callers that want
     * finer-grained control (or partial progress) should call
     * {@link #rotateSet(UUID, UUID)} per set instead.
     *
     * @return the number of sets that were re-encrypted
     */
    int rotateOwnerSets(UUID ownerId);

    /**
     * Counts the sets of {@code ownerId} whose key version is not the current
     * one, without loading any ciphertext.
     */
    long countSetsNeedingRotation(UUID ownerId);
}
