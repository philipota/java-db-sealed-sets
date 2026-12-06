package com.dbsealedsets.keyvaultdb;

/**
 * Grouping of the database kind, table prefix and schema used to build a
 * {@link KeyVaultTableName} and bootstrap the schema.
 */
public record KeyVaultSettings(String dbKind, String tablePrefix, String schema) {
}