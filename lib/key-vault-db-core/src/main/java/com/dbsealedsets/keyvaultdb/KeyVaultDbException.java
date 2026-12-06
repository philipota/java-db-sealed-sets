package com.dbsealedsets.keyvaultdb;

/**
 * Runtime failure of the extension.
 *
 * <p>Messages are deliberately generic: they never contain key material and
 * should not be shown to end users as-is. The {@linkplain #getCause() cause}
 * may retain infrastructure details (file paths, SQL, driver messages) for
 * local logging and diagnostics; it must not be surfaced to end users either.
 * Callers should branch on {@link #code()} instead of parsing messages.
 */
public class KeyVaultDbException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final KeyVaultErrorCode code;

    /** Creates an exception classified as {@link KeyVaultErrorCode#INTERNAL}. */
    public KeyVaultDbException(String message) {
        this(KeyVaultErrorCode.INTERNAL, message, null);
    }

    /** Creates an exception classified as {@link KeyVaultErrorCode#INTERNAL}. */
    public KeyVaultDbException(String message, Throwable cause) {
        this(KeyVaultErrorCode.INTERNAL, message, cause);
    }

    /** Creates an exception with an explicit stable error code. */
    public KeyVaultDbException(KeyVaultErrorCode code, String message) {
        this(code, message, null);
    }

    /** Creates an exception with an explicit stable error code and cause. */
    public KeyVaultDbException(KeyVaultErrorCode code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    /** The stable classification of this failure. */
    public KeyVaultErrorCode code() {
        return code;
    }
}
