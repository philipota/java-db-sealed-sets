package com.dbsealedsets.keyvaultdb.jpa;

import com.dbsealedsets.keyvaultdb.KeyVaultDbException;
import com.dbsealedsets.keyvaultdb.KeyVaultErrorCode;
import com.dbsealedsets.keyvaultdb.KeyVaultTableName;
import liquibase.Contexts;
import liquibase.GlobalConfiguration;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.Scope;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.exception.LiquibaseException;
import liquibase.lockservice.DatabaseChangeLogLock;
import liquibase.lockservice.LockService;
import liquibase.lockservice.LockServiceFactory;
import liquibase.resource.ClassLoaderResourceAccessor;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Applies or validates the Liquibase changelog that creates the Key Vault DB
 * table and its owner index. No DDL is embedded in Java: every change lives in
 * {@code classpath:db/keyvaultdb/changelog.yaml}.
 */
public final class KeyVaultSchemaMigrator {

    public static final String DEFAULT_CHANGELOG_TABLE = "keyvaultdb_changelog";

    public static final int DEFAULT_LOCK_WAIT_SECONDS = 30;

    public static final int DEFAULT_ATTEMPTS = 3;

    /** Default stale-lock threshold in seconds; {@code 0} disables force-release. */
    public static final int DEFAULT_STALE_LOCK_SECONDS = 0;

    private static final Logger LOG = Logger.getLogger(KeyVaultSchemaMigrator.class.getName());

    /** Stable, non-sensitive client message for an out-of-date schema. */
    static final String SCHEMA_NOT_MIGRATED_MESSAGE = "Key Vault DB schema is not migrated: "
            + "set quarkus.key-vault-db.schema-management=migrate or apply the changelog out of band";

    private static final Set<String> SUPPORTED = Set.of(
            "postgresql", "mariadb", "h2", "mysql", "mssql", "oracle");

    private static final long RETRY_BACKOFF_MILLIS = 1_000L;

    private static final String CHANGELOG = "db/keyvaultdb/changelog.yaml";

    private KeyVaultSchemaMigrator() {
    }

    /**
     * Migrates the database to the current Key Vault DB schema, using the
     * default lock wait and attempt count.
     *
     * @param dataSource          datasource used for the migration
     * @param dbKind              Quarkus datasource kind ({@code h2}, {@code postgresql}, ...)
     * @param table               validated physical table and index names
     * @param changelogTableName  base name of the Liquibase changelog table
     */
    public static void migrate(DataSource dataSource, String dbKind,
                               KeyVaultTableName table, String changelogTableName) {
        migrate(dataSource, dbKind, table, changelogTableName,
                DEFAULT_LOCK_WAIT_SECONDS, DEFAULT_ATTEMPTS, DEFAULT_STALE_LOCK_SECONDS);
    }

    /**
     * Migrates the database to the current Key Vault DB schema, keeping the
     * default stale-lock handling (force-release disabled).
     *
     * @param dataSource          datasource used for the migration
     * @param dbKind              Quarkus datasource kind ({@code h2}, {@code postgresql}, ...)
     * @param table               validated physical table and index names
     * @param changelogTableName  base name of the Liquibase changelog table
     * @param lockWaitSeconds     how long to wait for the Liquibase changelog lock
     * @param attempts            maximum number of attempts, at least one
     */
    public static void migrate(DataSource dataSource, String dbKind,
                               KeyVaultTableName table, String changelogTableName,
                               int lockWaitSeconds, int attempts) {
        migrate(dataSource, dbKind, table, changelogTableName,
                lockWaitSeconds, attempts, DEFAULT_STALE_LOCK_SECONDS);
    }

    /**
     * Migrates the database to the current Key Vault DB schema.
     *
     * <p>Transient Liquibase failures are retried up to {@code attempts} times
     * with a short backoff. After the last failure the exception is classified
     * as {@link KeyVaultErrorCode#TRANSIENT}; its cause is kept for logs but its
     * message never contains SQL.
     *
     * <p>When {@code staleLockSeconds} is positive, a Liquibase changelog lock
     * older than that threshold is force-released before the update. A younger
     * lock (or any lock when stale handling is disabled) is left in place and
     * the normal Liquibase lock wait applies; a timeout surfaces as
     * {@link KeyVaultErrorCode#TRANSIENT}.
     *
     * @param dataSource          datasource used for the migration
     * @param dbKind              Quarkus datasource kind ({@code h2}, {@code postgresql}, ...)
     * @param table               validated physical table and index names
     * @param changelogTableName  base name of the Liquibase changelog table
     * @param lockWaitSeconds     how long to wait for the Liquibase changelog lock
     * @param attempts            maximum number of attempts, at least one
     * @param staleLockSeconds    age after which a held lock is force-released;
     *                            {@code 0} or negative disables force-release
     */
    public static void migrate(DataSource dataSource, String dbKind,
                               KeyVaultTableName table, String changelogTableName,
                               int lockWaitSeconds, int attempts, int staleLockSeconds) {
        // Validate and normalize the kind even though Liquibase detects the
        // dialect from the JDBC connection itself.
        normalize(dbKind);
        int maxAttempts = Math.max(1, attempts);
        Exception last = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                apply(dataSource, table, changelogTableName, lockWaitSeconds, staleLockSeconds);
                return;
            } catch (SQLException | LiquibaseException e) {
                last = e;
                if (attempt < maxAttempts && !sleepBeforeRetry()) {
                    throw new KeyVaultDbException(KeyVaultErrorCode.TRANSIENT,
                            "Interrupted while retrying the Key Vault DB schema migration", e);
                }
            }
        }
        throw new KeyVaultDbException(KeyVaultErrorCode.TRANSIENT,
                "Failed to apply the Key Vault DB schema migration", last);
    }

    /**
     * Checks that every change set in the Key Vault DB changelog has run.
     *
     * @throws KeyVaultDbException with {@link KeyVaultErrorCode#SCHEMA} when a
     *         change set is unrun, the schema cannot be read or Liquibase fails;
     *         the message never contains SQL or file paths
     */
    public static void validate(DataSource dataSource, String dbKind,
                                KeyVaultTableName table, String changelogTableName) {
        normalize(dbKind);
        try {
            withLiquibase(dataSource, table, changelogTableName, liquibase -> {
                if (!liquibase.listUnrunChangeSets(new Contexts(), new LabelExpression()).isEmpty()) {
                    throw new SchemaNotMigratedException();
                }
                return null;
            });
        } catch (SchemaNotMigratedException e) {
            throw new KeyVaultDbException(KeyVaultErrorCode.SCHEMA, SCHEMA_NOT_MIGRATED_MESSAGE);
        } catch (SQLException | LiquibaseException e) {
            throw new KeyVaultDbException(KeyVaultErrorCode.SCHEMA,
                    "Key Vault DB schema validation failed", e);
        }
    }

    private static void apply(DataSource dataSource, KeyVaultTableName table,
                              String changelogTableName, int lockWaitSeconds,
                              int staleLockSeconds)
            throws SQLException, LiquibaseException {
        long waitSeconds = Math.max(1, lockWaitSeconds);
        // Liquibase 4.29 removed the Liquibase#setDatabaseChangeLogLockWaitTime/
        // #setDatabaseChangeLogLockPollRate setters in favour of GlobalConfiguration.
        // Set both in a child scope so concurrent migrations are unaffected.
        // The wait time is expressed in minutes; round up so a sub-minute
        // configured value still waits at least once.
        long waitMinutes = (waitSeconds + 59L) / 60L;
        long pollSeconds = 1L;
        try {
            Scope.child(Map.of(
                            GlobalConfiguration.CHANGELOGLOCK_WAIT_TIME.getKey(), waitMinutes,
                            GlobalConfiguration.CHANGELOGLOCK_POLL_RATE.getKey(), pollSeconds),
                    () -> withLiquibase(dataSource, table, changelogTableName, liquibase -> {
                        handleHeldLock(liquibase, staleLockSeconds);
                        liquibase.update(new Contexts(), new LabelExpression());
                        return null;
                    }));
        } catch (KeyVaultDbException e) {
            // Preflight failures are already classified (e.g. SCHEMA) and must
            // not be retried or downgraded to a generic Liquibase failure.
            throw e;
        } catch (LiquibaseException e) {
            throw e;
        } catch (SQLException e) {
            throw e;
        } catch (Exception e) {
            throw new LiquibaseException(e);
        }
    }

    /**
     * Handles an already held changelog lock before the update.
     *
     * <p>A lock older than {@code staleLockSeconds} is force-released (when
     * stale handling is enabled). A younger lock, or any lock while stale
     * handling is disabled, is waited on through Liquibase's own lock service
     * so the configured wait time applies and a timeout is reported as
     * {@link KeyVaultErrorCode#TRANSIENT}. Waiting explicitly matters because
     * Liquibase's fast-check can skip lock acquisition when no change set is
     * pending; an operator-held lock must still fail predictably. The log line
     * names only the lock id and age, never a secret or connection detail.
     */
    private static void handleHeldLock(Liquibase liquibase, int staleLockSeconds)
            throws LiquibaseException {
        DatabaseChangeLogLock[] locks = liquibase.listLocks();
        if (locks.length == 0) {
            return;
        }
        long now = System.currentTimeMillis();
        if (staleLockSeconds > 0) {
            for (DatabaseChangeLogLock lock : locks) {
                Date granted = lock.getLockGranted();
                if (granted == null) {
                    continue;
                }
                long ageMillis = now - granted.getTime();
                if (ageMillis > staleLockSeconds * 1000L) {
                    liquibase.forceReleaseLocks();
                    LOG.info("Released stale Key Vault DB Liquibase changelog lock id="
                            + lock.getId() + " ageSeconds=" + (ageMillis / 1000L));
                    return;
                }
            }
        }
        // A live lock: wait for the configured Liquibase timeout, then let the
        // normal update path acquire the lock itself. Releasing immediately
        // avoids holding a lock when no change set is pending.
        LockService lockService = LockServiceFactory.getInstance()
                .getLockService(liquibase.getDatabase());
        lockService.init();
        lockService.waitForLock();
        lockService.releaseLock();
    }

    /**
     * Shared changelog setup. The action always runs with a fully configured
     * Liquibase instance, and both Liquibase and the JDBC connection are closed
     * on every path, including failures during setup.
     */
    private static <T> T withLiquibase(DataSource dataSource, KeyVaultTableName table,
                                       String changelogTableName, LiquibaseAction<T> action)
            throws SQLException, LiquibaseException {
        String baseChangelogTable = changelogTableName == null || changelogTableName.isBlank()
                ? DEFAULT_CHANGELOG_TABLE : changelogTableName;
        String changelogTable = changelogTable(baseChangelogTable, table);

        Connection connection = dataSource.getConnection();
        Liquibase liquibase = null;
        try {
            requireConfiguredSchema(connection, table);
            JdbcConnection jdbcConnection = new JdbcConnection(connection);
            Database database = DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(jdbcConnection);
            if (!table.schema().isEmpty()) {
                database.setDefaultSchemaName(table.schema());
            }
            database.setDatabaseChangeLogTableName(changelogTable);
            database.setDatabaseChangeLogLockTableName(lockTable(changelogTable));

            liquibase = new Liquibase(CHANGELOG, new ClassLoaderResourceAccessor(), database);
            liquibase.getChangeLogParameters().set("table", table.tableName());
            liquibase.getChangeLogParameters().set("index", table.index());
            return action.run(liquibase);
        } finally {
            if (liquibase != null) {
                try {
                    liquibase.close();
                } catch (LiquibaseException ignored) {
                    // Nothing more we can do while unwinding.
                }
            }
            try {
                connection.close();
            } catch (SQLException ignored) {
                // Nothing more we can do while unwinding.
            }
        }
    }

    /**
     * Fails before Liquibase touches the database when the configured schema
     * does not exist. The library never creates schemas: that stays a
     * deployment/DBA responsibility. Schema names are compared without regard
     * to case because unquoted identifiers are folded (upper-case on H2 and
     * Oracle, lower-case on the other supported databases).
     */
    private static void requireConfiguredSchema(Connection connection, KeyVaultTableName table)
            throws SQLException {
        String schema = table.schema();
        if (schema.isEmpty()) {
            return;
        }
        try (ResultSet result = connection.getMetaData().getSchemas()) {
            while (result.next()) {
                String candidate = result.getString("TABLE_SCHEM");
                if (candidate != null && candidate.equalsIgnoreCase(schema)) {
                    return;
                }
            }
        }
        throw new KeyVaultDbException(KeyVaultErrorCode.SCHEMA,
                "configured schema does not exist: " + schema);
    }

    private static boolean sleepBeforeRetry() {
        try {
            Thread.sleep(RETRY_BACKOFF_MILLIS);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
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

    /** The Liquibase lock table paired with a changelog table. */
    static String lockTable(String changelogTable) {
        return changelogTable + "_lk";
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

    @FunctionalInterface
    private interface LiquibaseAction<T> {
        T run(Liquibase liquibase) throws LiquibaseException;
    }

    /** Internal marker, converted to a typed public exception by {@link #validate}. */
    private static final class SchemaNotMigratedException extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }
}
