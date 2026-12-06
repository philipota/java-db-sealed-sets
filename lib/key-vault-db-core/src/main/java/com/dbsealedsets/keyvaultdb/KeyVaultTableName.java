package com.dbsealedsets.keyvaultdb;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Builds the physical table, schema and index names for the secret-set store.
 *
 * <p>The database kind is normalized from common aliases ({@code postgres},
 * {@code pgsql}, {@code sqlserver}). An unknown kind is rejected with a
 * {@link KeyVaultErrorCode#VALIDATION} error instead of silently assuming
 * PostgreSQL, so a misconfigured datasource cannot produce a table that differs
 * from the one the migrator targets.
 *
 * <p>Every identifier authored by the project is capped at
 * {@value #MAX_IDENTIFIER_LENGTH} characters so the same configuration is valid
 * on every supported database. The tightest historical limit is older Oracle
 * (30 characters); PostgreSQL, MySQL/MariaDB and SQL Server allow more, but the
 * lower common denominator keeps the schema portable.
 */
public class KeyVaultTableName {

    public static final String TABLE_SUFFIX = "secret_sets";

    public static final int MAX_IDENTIFIER_LENGTH = 30;

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private static final Set<String> SUPPORTED_DB_KINDS = Set.of(
            "postgresql", "h2", "mariadb", "mysql", "mssql", "oracle");

    private final String table;
    private final String tableName;
    private final String schema;
    private final String index;
    private final String dbKind;

    public KeyVaultTableName(String tablePrefix, String schema) {
        this(tablePrefix, schema, "postgresql");
    }

    public KeyVaultTableName(String tablePrefix, String schema, String dbKind) {
        String kind = normalizeDbKind(dbKind);
        this.dbKind = kind;

        String prefix = validateIdentifier("quarkus.key-vault-db.table-prefix", tablePrefix, false, MAX_IDENTIFIER_LENGTH);
        String schemaName = normalizeSchema(schema, MAX_IDENTIFIER_LENGTH);

        String localTable = prefix + TABLE_SUFFIX;
        checkLength("table name", localTable, MAX_IDENTIFIER_LENGTH);
        this.tableName = localTable;
        this.schema = schemaName;
        this.table = schemaName.isEmpty() ? localTable : schemaName + "." + localTable;

        String suffix = "oracle".equals(kind) ? "_oidx" : "_owner_idx";
        this.index = localTable + suffix;
        checkLength("index name", index, MAX_IDENTIFIER_LENGTH);
    }

    public String table() {
        return table;
    }

    public String schema() {
        return schema;
    }

    public String tableName() {
        return tableName;
    }

    public String index() {
        return index;
    }

    public String dbKind() {
        return dbKind;
    }

    private static String normalizeSchema(String schema, int max) {
        if (schema == null || schema.isEmpty()) {
            return "";
        }
        return validateIdentifier("quarkus.key-vault-db.schema", schema, true, max);
    }

    private static String validateIdentifier(String property, String value, boolean allowEmpty, int max) {
        if (allowEmpty && (value == null || value.isEmpty())) {
            return "";
        }
        if (value == null || value.isEmpty()) {
            throw new KeyVaultDbException(KeyVaultErrorCode.VALIDATION, property
                    + " must not be empty; use the default value or a valid SQL identifier");
        }
        if (!IDENTIFIER.matcher(value).matches()) {
            throw new KeyVaultDbException(KeyVaultErrorCode.VALIDATION, property
                    + " must match ^[A-Za-z_][A-Za-z0-9_]*$: it must start with a letter or"
                    + " underscore, contain only letters, digits and underscores, and must not"
                    + " contain '.', ';' or whitespace");
        }
        checkLength(property, value, max);
        return value;
    }

    private static void checkLength(String what, String identifier, int max) {
        if (identifier.length() > max) {
            throw new KeyVaultDbException(KeyVaultErrorCode.VALIDATION, what + " is longer than " + max
                    + " characters; shorten quarkus.key-vault-db.table-prefix or"
                    + " quarkus.key-vault-db.schema");
        }
    }

    private static String normalizeDbKind(String raw) {
        String kind = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if ("postgres".equals(kind) || "pgsql".equals(kind)) {
            kind = "postgresql";
        }
        if ("sqlserver".equals(kind)) {
            kind = "mssql";
        }
        if (!SUPPORTED_DB_KINDS.contains(kind)) {
            throw new KeyVaultDbException(KeyVaultErrorCode.VALIDATION,
                    "Unsupported database kind for Key Vault DB: "
                    + "expected one of postgresql, mariadb, h2, mysql, mssql, oracle");
        }
        return kind;
    }
}
