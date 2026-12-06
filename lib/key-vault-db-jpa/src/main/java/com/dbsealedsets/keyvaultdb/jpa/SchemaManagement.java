package com.dbsealedsets.keyvaultdb.jpa;

import com.dbsealedsets.keyvaultdb.KeyVaultDbException;
import com.dbsealedsets.keyvaultdb.KeyVaultErrorCode;

import java.util.Locale;

/**
 * Controls what the extension does with the Key Vault DB schema at startup.
 *
 * <p>{@link #NONE} performs no DDL, {@link #VALIDATE} only checks that every
 * changelog change set has run, and {@link #MIGRATE} applies the changelog.
 */
public enum SchemaManagement {

    /** Do nothing; the schema must be managed out of band. */
    NONE,

    /** Fail startup when the changelog has unrun change sets. */
    VALIDATE,

    /** Apply the changelog (default). */
    MIGRATE;

    /**
     * Parses the configured value case-insensitively.
     *
     * @throws KeyVaultDbException with {@link KeyVaultErrorCode#VALIDATION} for an
     *         unknown value, so misconfiguration fails clearly at startup
     */
    public static SchemaManagement parse(String raw) {
        String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty()) {
            return VALIDATE;
        }
        return switch (value) {
            case "none" -> NONE;
            case "validate" -> VALIDATE;
            case "migrate" -> MIGRATE;
            default -> throw new KeyVaultDbException(KeyVaultErrorCode.VALIDATION,
                    "quarkus.key-vault-db.schema-management must be one of: none, validate, migrate");
        };
    }
}
