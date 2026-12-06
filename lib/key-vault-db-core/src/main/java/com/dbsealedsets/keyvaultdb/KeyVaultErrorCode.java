package com.dbsealedsets.keyvaultdb;

/**
 * Stable, non-sensitive classification of a {@link KeyVaultDbException}.
 *
 * <p>Callers can branch on the code without parsing the (deliberately generic)
 * exception message. The code never reveals key material, file paths or SQL.
 */
public enum KeyVaultErrorCode {

    /** The set does not exist, or the caller is not allowed to see it. */
    NOT_FOUND_OR_DENIED,

    /** The row was written with a key version that is no longer available. */
    KEY_VERSION_UNSUPPORTED,

    /** The stored key fingerprint does not match the configured key for that version. */
    KEY_MISMATCH,

    /** Stored ciphertext is corrupt or cannot be decrypted with the resolved key. */
    UNREADABLE,

    /** An argument violates the documented limits or null/blank policy. */
    VALIDATION,

    /** A concurrent modification was detected (optimistic locking). */
    CONFLICT,

    /** A transient persistence failure; retrying may succeed. */
    TRANSIENT,

    /** The Key Vault DB schema is missing, out of date or could not be managed. */
    SCHEMA,

    /** An unexpected internal failure (for example an encryption error). */
    INTERNAL
}
