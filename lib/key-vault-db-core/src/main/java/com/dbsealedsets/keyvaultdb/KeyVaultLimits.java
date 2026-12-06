package com.dbsealedsets.keyvaultdb;

/**
 * Hard limits enforced by the library.
 *
 * <p>Inputs outside these limits fail with
 * {@link KeyVaultDbException} carrying {@link KeyVaultErrorCode#VALIDATION}.
 * The limits are intentionally generous for secret sets while keeping every
 * operation bounded and memory-safe.
 */
public final class KeyVaultLimits {

    /** Maximum size of a set name, in UTF-8 bytes (matches the VARCHAR(255) column). */
    public static final int MAX_NAME_BYTES = 255;

    /** Maximum size of an entry key, in UTF-8 bytes. */
    public static final int MAX_KEY_BYTES = 255;

    /** Maximum size of one entry value, in UTF-8 bytes. */
    public static final int MAX_VALUE_BYTES = 65_535;

    /** Maximum number of entries in one secret set. */
    public static final int MAX_ENTRIES = 10_000;

    /** Maximum encoded plaintext size of a whole secret set, in bytes (8 MiB). */
    public static final int MAX_PLAINTEXT_BYTES = 8 * 1024 * 1024;

    /**
     * Maximum Base64 length accepted for a stored blob: the encoding of
     * {@link #MAX_PLAINTEXT_BYTES} plus a 16-byte GCM tag. Stored blobs above
     * this cap are rejected as unreadable before Base64 decoding.
     */
    public static final int MAX_BASE64_CHARS = ((MAX_PLAINTEXT_BYTES + 16 + 2) / 3) * 4;

    /** Maximum page size accepted by {@link KeyVaultDb#listSets(java.util.UUID, int, int)}. */
    public static final int MAX_PAGE_SIZE = 1_000;

    /** Default pessimistic row-lock timeout, in milliseconds. */
    public static final int DEFAULT_LOCK_TIMEOUT_MS = 5_000;

    private KeyVaultLimits() {
    }
}
