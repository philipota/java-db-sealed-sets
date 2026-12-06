package com.dbsealedsets.keyvaultdb.jpa;

import com.dbsealedsets.keyvaultdb.KeyVaultDbException;
import com.dbsealedsets.keyvaultdb.KeyVaultErrorCode;
import com.dbsealedsets.keyvaultdb.KeyVaultTableName;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.exception.LiquibaseException;
import liquibase.resource.ClassLoaderResourceAccessor;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Set;

/**
 * Runs the Liquibase changelog that creates the Key Vault DB table and its
 * owner index. No DDL is embedded in Java: every change lives in
 * {@code classpath:db/keyvaultdb/changelog.yaml}.
 */
public final class KeyVaultSchemaMigrator {

    public static final String DEFAULT_CHANGELOG_TABLE = "keyvaultdb_changelog";

    private static final Set<String> SUPPORTED = Set.of(
            "postgresql", "mariadb", "h2", "mysql", "mssql", "oracle");

    private KeyVaultSchemaMigrator() {
    }

    /**
     * Migrates the database to the current Key Vault DB schema.
     *
     * @param dataSource          datasource used for the migration
     * @param dbKind              Quarkus datasource kind ({@code h2}, {@code postgresql}, ...)
     * @param table               validated physical table and index names
     * @param changelogTableName  base name of the Liquibase changelog table
     */
    public static void migrate(DataSource dataSource, String dbKind,
                               KeyVaultTableName table, String changelogTableName) {
        // Validate and normalize the kind even though Liquibase detects the
        // dialect from the JDBC connection itself.
        normalize(dbKind);
        String baseChangelogTable = changelogTableName == null || changelogTableName.isBlank()
                ? DEFAULT_CHANGELOG_TABLE : changelogTableName;
        String changelogTable = changelogTable(baseChangelogTable, table);

        Connection connection = null;
        Liquibase liquibase = null;
        try {
            connection = dataSource.getConnection();
            JdbcConnection jdbcConnection = new JdbcConnection(connection);
            Database database = DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(jdbcConnection);
            if (!table.schema().isEmpty()) {
                database.setDefaultSchemaName(table.schema());
            }
            database.setDatabaseChangeLogTableName(changelogTable);
            database.setDatabaseChangeLogLockTableName(changelogTable + "_lk");

            liquibase = new Liquibase("db/keyvaultdb/changelog.yaml",
                    new ClassLoaderResourceAccessor(), database);
            liquibase.getChangeLogParameters().set("table", table.tableName());
            liquibase.getChangeLogParameters().set("index", table.index());
            liquibase.update(new Contexts(), new LabelExpression());
        } catch (SQLException | LiquibaseException e) {
            throw new KeyVaultDbException("Failed to apply the Key Vault DB schema migration", e);
        } finally {
            if (liquibase != null) {
                try {
                    liquibase.close();
                } catch (LiquibaseException ignored) {
                    // Nothing more we can do while unwinding.
                }
            }
            if (connection != null) {
                try {
                    connection.close();
                } catch (SQLException ignored) {
                    // Nothing more we can do while unwinding.
                }
            }
        }
    }

    /**
     * One changelog table per physical key-vault table, so applications using
     * different prefixes in the same schema each get their own migration state.
     * The default {@code kv_secret_sets} table keeps the plain base name. The
     * lock table is this name plus {@code _lk}, keeping both within Oracle's
     * 30-character identifier limit.
     */
    static String changelogTable(String base, KeyVaultTableName table) {
        String physical = table.tableName();
        if ("kv_secret_sets".equals(physical)) {
            return base;
        }
        String hash = Integer.toUnsignedString(physical.hashCode(), 36);
        return "keyvaultdb_" + hash + "_chglog";
    }

    static String normalize(String raw) {
        String kind = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if ("postgres".equals(kind) || "pgsql".equals(kind)) {
            kind = "postgresql";
        }
        if ("sqlserver".equals(kind)) {
            kind = "mssql";
        }
        if (!SUPPORTED.contains(kind)) {
            throw new KeyVaultDbException(KeyVaultErrorCode.VALIDATION,
                    "Unsupported database kind for Key Vault DB: "
                    + "expected one of postgresql, mariadb, h2, mysql, mssql, oracle");
        }
        return kind;
    }
}
