package com.dbsealedsets.secrets;

/**
 * SPI for the AES-256 master key source used by {@link TinkAeadProducer}.
 *
 * <p>The default implementation, {@link FileMasterKeyProvider}, reads the key from
 * the configured local files. A host application can replace it with its own
 * {@code @ApplicationScoped} bean to source the key from a KMS/HSM or a vault.</p>
 *
 * <p>Contract for implementations:</p>
 * <ul>
 *   <li>Return <strong>raw</strong> key bytes, never a base64 or PEM representation.</li>
 *   <li>{@link #currentKey()} and {@link #previousKey()} must return exactly 32 bytes,
 *       or {@code null} when the key is not available. An absent previous key is valid.</li>
 *   <li>Never log key material, wrapped blobs or any value that can be decoded into the key.</li>
 *   <li>The caller erases the returned array after using it. Implementations should not
 *       keep the returned array in a field; return a fresh copy per call when possible.</li>
 *   <li>A KMS/HSM adapter should use envelope encryption: ask the KMS to decrypt
 *       (unwrap) a stored data key, then return the resulting 32 plaintext bytes.
 *       The master key is never sent to the KMS in plaintext.</li>
 * </ul>
 */
public interface MasterKeyProvider {

    /**
     * Returns the current 32-byte AES key used for writes, or {@code null} when it
     * cannot be obtained. The caller owns the returned array and must erase it.
     */
    byte[] currentKey();

    /**
     * Returns the optional previous 32-byte AES key used only to read rows written
     * with {@code currentVersion() - 1}, or {@code null} when there is none.
     * The caller owns the returned array and must erase it.
     */
    byte[] previousKey();

    /**
     * Logical version of {@link #currentKey()}. A host adapter normally mirrors
     * {@code secrets.master-key.current-version}; the producer validates the
     * configured file-name version against its own configuration before boot.
     */
    int currentVersion();
}
