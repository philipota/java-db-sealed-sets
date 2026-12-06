package com.dbsealedsets.keyvaultdb.jpa;

import com.dbsealedsets.keyvaultdb.KeyVaultDbException;
import com.dbsealedsets.keyvaultdb.KeyVaultErrorCode;
import com.dbsealedsets.keyvaultdb.KeyVaultLimits;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

/**
 * Input validation shared by the JPA implementation and the codec.
 *
 * <p>Every helper raises {@link KeyVaultDbException} with
 * {@link KeyVaultErrorCode#VALIDATION} and a generic message; it never includes
 * the offending value.
 */
final class KeyVaultValidation {

    private static final String INVALID_OWNER = "Owner id must not be null";
    private static final String INVALID_SET_ID = "Set id must not be null";
    private static final String INVALID_NAME = "Set name must not be null or blank and must be at most "
            + KeyVaultLimits.MAX_NAME_BYTES + " UTF-8 bytes";
    private static final String INVALID_KEY = "Secret key must not be null or blank and must be at most "
            + KeyVaultLimits.MAX_KEY_BYTES + " UTF-8 bytes";
    private static final String INVALID_VALUE = "Secret value must be at most "
            + KeyVaultLimits.MAX_VALUE_BYTES + " UTF-8 bytes";
    private static final String TOO_MANY_ENTRIES = "Secret set must not contain more than "
            + KeyVaultLimits.MAX_ENTRIES + " entries";
    private static final String TOO_LARGE = "Secret set plaintext must be at most "
            + KeyVaultLimits.MAX_PLAINTEXT_BYTES + " bytes";
    private static final String INVALID_SECRETS = "Secret set must not be null";

    private KeyVaultValidation() {
    }

    static void requireOwner(UUID ownerId) {
        if (ownerId == null) {
            throw new KeyVaultDbException(KeyVaultErrorCode.VALIDATION, INVALID_OWNER);
        }
    }

    static void requireSetId(UUID setId) {
        if (setId == null) {
            throw new KeyVaultDbException(KeyVaultErrorCode.VALIDATION, INVALID_SET_ID);
        }
    }

    static void requireName(String name) {
        if (name == null || name.isBlank()
                || utf8Length(name) > KeyVaultLimits.MAX_NAME_BYTES) {
            throw new KeyVaultDbException(KeyVaultErrorCode.VALIDATION, INVALID_NAME);
        }
    }

    static void requireKey(String key) {
        if (key == null || key.isBlank()
                || utf8Length(key) > KeyVaultLimits.MAX_KEY_BYTES) {
            throw new KeyVaultDbException(KeyVaultErrorCode.VALIDATION, INVALID_KEY);
        }
    }

    /** A {@code null} value is allowed and stores an explicit null entry. */
    static void requireValueSize(String value) {
        if (value != null && utf8Length(value) > KeyVaultLimits.MAX_VALUE_BYTES) {
            throw new KeyVaultDbException(KeyVaultErrorCode.VALIDATION, INVALID_VALUE);
        }
    }

    static void requireEntryCount(int count) {
        if (count < 0 || count > KeyVaultLimits.MAX_ENTRIES) {
            throw new KeyVaultDbException(KeyVaultErrorCode.VALIDATION, TOO_MANY_ENTRIES);
        }
    }

    static void requirePlaintextSize(long size) {
        if (size < 0 || size > KeyVaultLimits.MAX_PLAINTEXT_BYTES) {
            throw new KeyVaultDbException(KeyVaultErrorCode.VALIDATION, TOO_LARGE);
        }
    }

    /** Validates a full secret map (null map, entry count, every key and value). */
    static void requireSecrets(Map<String, String> secrets) {
        if (secrets == null) {
            throw new KeyVaultDbException(KeyVaultErrorCode.VALIDATION, INVALID_SECRETS);
        }
        requireEntryCount(secrets.size());
        for (Map.Entry<String, String> entry : secrets.entrySet()) {
            requireKey(entry.getKey());
            requireValueSize(entry.getValue());
        }
    }

    static int utf8Length(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }
}
