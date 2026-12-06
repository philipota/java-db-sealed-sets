package com.dbsealedsets.keyvaultdb;

/** Runtime failure of the extension. Messages are deliberately generic:
 *  no key material, file path or SQL detail is ever exposed. */
public class KeyVaultDbException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public KeyVaultDbException(String message) {
        super(message);
    }

    public KeyVaultDbException(String message, Throwable cause) {
        super(message, cause);
    }
}
