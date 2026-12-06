package com.dbsealedsets.keyvaultdb.jpa;

import com.dbsealedsets.keyvaultdb.KeyVaultTableName;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Logger;

/**
 * Database under test for the JPA module.
 *
 * <p>Without configuration every test gets its own throw-away in-memory H2
 * database, exactly like the original H2-only tests. When
 * {@code kvdb.test.jdbc-url} is set (the database scripts and CI do this), the
 * tests run against that shared server database instead. In both modes every
 * test uses a random table prefix, so concurrently or sequentially shared
 * databases do not collide, and {@link #cleanup(DataSource, KeyVaultTableName)}
 * removes the tables the test created.
 *
 * <p>Properties:
 * <ul>
 *   <li>{@code kvdb.test.db-kind} - Quarkus datasource kind (default {@code h2})</li>
 *   <li>{@code kvdb.test.jdbc-url} - absent means a unique in-memory H2 database</li>
 *   <li>{@code kvdb.test.username} - database user</li>
 *   <li>{@code kvdb.test.password} - database password</li>
 * </ul>
 */
final class TestDatabase {

    private static final String DB_KIND_PROPERTY = "kvdb.test.db-kind";
    private static final String JDBC_URL_PROPERTY = "kvdb.test.jdbc-url";
    private static final String USERNAME_PROPERTY = "kvdb.test.username";
    private static final String PASSWORD_PROPERTY = "kvdb.test.password";

    private static final String DEFAULT_DB_KIND = "h2";
    private static final String DEFAULT_H2_USER = "sa";
    private static final int UNIQUE_SUFFIX_LENGTH = 5;
    private static final char[] PREFIX_ALPHABET = "abcdefghijklmnopqrstuvwxyz".toCharArray();

    private final String dbKind;
    private final String jdbcUrl;
    private final String username;
    private final String password;
    /**
     * This test's data space: the unique prefix names a distinct physical table.
     * It is portable to every supported database, including Oracle, where a
     * schema is a user and therefore cannot be used for cheap per-test isolation.
     */
    private final String uniquePrefix;
    private final String previousNamingPrefix;

    TestDatabase() {
        this.uniquePrefix = generateUniquePrefix();
        this.previousNamingPrefix = System.getProperty(KeyVaultNamingStrategy.PREFIX_PROPERTY);
        String configuredUrl = System.getProperty(JDBC_URL_PROPERTY);
        if (configuredUrl == null || configuredUrl.isBlank()) {
            // No explicit database: keep the historical behaviour and give this
            // test its own in-memory H2 database.
            this.dbKind = DEFAULT_DB_KIND;
            this.jdbcUrl = "jdbc:h2:mem:" + uniquePrefix + ";DB_CLOSE_DELAY=-1";
            this.username = System.getProperty(USERNAME_PROPERTY, DEFAULT_H2_USER);
            this.password = System.getProperty(PASSWORD_PROPERTY, "");
        } else {
            this.dbKind = normalizeDbKind(System.getProperty(DB_KIND_PROPERTY, DEFAULT_DB_KIND));
            this.jdbcUrl = configuredUrl.trim();
            this.username = System.getProperty(USERNAME_PROPERTY, "");
            this.password = System.getProperty(PASSWORD_PROPERTY, "");
        }
    }

    /** A fresh datasource for {@link #jdbcUrl}; connections are not pooled. */
    DataSource dataSource() {
        return new DriverManagerDataSource(jdbcUrl, username, password);
    }

    String dbKind() {
        return dbKind;
    }

    /**
     * Short, random prefix suitable for table names on every supported
     * database, including Oracle's 30-character identifier limit.
     */
    String uniquePrefix() {
        return uniquePrefix;
    }

    /** Prefix for {@link KeyVaultTableName}: unique per test, including the separator. */
    String tablePrefix() {
        return uniquePrefix + "_";
    }

    /**
     * Points {@link KeyVaultNamingStrategy} at this test's table prefix. The
     * naming strategy is instantiated by Hibernate through its no-arg
     * constructor, which reads MicroProfile Config (falling back to system
     * properties in these plain unit tests).
     */
    void applyNamingConfiguration() {
        System.setProperty(KeyVaultNamingStrategy.PREFIX_PROPERTY, tablePrefix());
    }

    /** Restores the naming-strategy property observed before the test. */
    void restoreNamingConfiguration() {
        if (previousNamingPrefix == null) {
            System.clearProperty(KeyVaultNamingStrategy.PREFIX_PROPERTY);
        } else {
            System.setProperty(KeyVaultNamingStrategy.PREFIX_PROPERTY, previousNamingPrefix);
        }
    }

    /**
     * Drops the key-vault table and the changelog and lock tables derived from
     * it. Best effort: a table that is already gone (or that the current user
     * cannot see) is skipped, and cleanup never fails a test.
     */
    void cleanup(DataSource dataSource, KeyVaultTableName table) {
        try (Connection connection = dataSource.getConnection()) {
            String changelog = KeyVaultSchemaMigrator.changelogTable(
                    KeyVaultSchemaMigrator.DEFAULT_CHANGELOG_TABLE, table);
            dropIfPresent(connection, table.schema(), table.tableName());
            dropIfPresent(connection, table.schema(), changelog + "_lk");
            dropIfPresent(connection, table.schema(), changelog);
        } catch (SQLException e) {
            warn("could not clean up " + table.tableName() + ": " + e.getMessage());
        }
    }

    /** The connection's current schema, falling back to its catalog. */
    String currentSchema(DataSource dataSource) {
        try (Connection connection = dataSource.getConnection()) {
            return schemaOf(connection);
        } catch (SQLException e) {
            throw new IllegalStateException("cannot read the current schema", e);
        }
    }

    private static void dropIfPresent(Connection connection, String schema, String name)
            throws SQLException {
        String effectiveSchema = schema.isEmpty() ? schemaOf(connection) : schema;
        if (!tableExists(connection, effectiveSchema, name)) {
            return;
        }
        String qualified = effectiveSchema == null || effectiveSchema.isEmpty()
                ? name : effectiveSchema + "." + name;
        try (var statement = connection.createStatement()) {
            statement.execute("DROP TABLE " + qualified);
        }
    }

    private static boolean tableExists(Connection connection, String schema, String name)
            throws SQLException {
        DatabaseMetaData metadata = connection.getMetaData();
        try (ResultSet tables = metadata.getTables(
                connection.getCatalog(), schema, null, null)) {
            while (tables.next()) {
                String candidate = tables.getString("TABLE_NAME");
                if (candidate == null || !candidate.equalsIgnoreCase(name)) {
                    continue;
                }
                String candidateSchema = tables.getString("TABLE_SCHEM");
                // Some drivers (notably MySQL/MariaDB) leave TABLE_SCHEM null
                // and report the database as the catalog instead.
                if (schema == null || schema.isEmpty() || candidateSchema == null
                        || candidateSchema.equalsIgnoreCase(schema)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String schemaOf(Connection connection) throws SQLException {
        String schema = connection.getSchema();
        if (schema == null || schema.isBlank()) {
            schema = connection.getCatalog();
        }
        return schema;
    }

    private static String normalizeDbKind(String raw) {
        // KeyVaultTableName validates and normalizes the supported kinds
        // (including the postgres/pgsql/sqlserver aliases).
        return new KeyVaultTableName("kv_", "", raw).dbKind();
    }

    private static String generateUniquePrefix() {
        StringBuilder prefix = new StringBuilder(UNIQUE_SUFFIX_LENGTH + 1).append('t');
        ThreadLocalRandom random = ThreadLocalRandom.current();
        for (int i = 0; i < UNIQUE_SUFFIX_LENGTH; i++) {
            prefix.append(PREFIX_ALPHABET[random.nextInt(PREFIX_ALPHABET.length)]);
        }
        return prefix.toString();
    }

    private static void warn(String message) {
        System.err.println("TestDatabase: " + message);
    }

    /** Minimal {@link DataSource} over {@link DriverManager}, no pooling. */
    private static final class DriverManagerDataSource implements DataSource {

        private final String url;
        private final String user;
        private final String password;

        private DriverManagerDataSource(String url, String user, String password) {
            this.url = url;
            this.user = user;
            this.password = password;
        }

        @Override
        public Connection getConnection() throws SQLException {
            return DriverManager.getConnection(url, user, password);
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return DriverManager.getConnection(url, username, password);
        }

        @Override
        public PrintWriter getLogWriter() {
            return null;
        }

        @Override
        public void setLogWriter(PrintWriter out) {
            // Not used by the tests.
        }

        @Override
        public void setLoginTimeout(int seconds) {
            // Not used by the tests.
        }

        @Override
        public int getLoginTimeout() {
            return 0;
        }

        @Override
        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            throw new SQLFeatureNotSupportedException();
        }

        @Override
        public <T> T unwrap(Class<T> iface) throws SQLException {
            if (iface.isInstance(this)) {
                return iface.cast(this);
            }
            throw new SQLException("not a wrapper for " + iface.getName());
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) {
            return iface.isInstance(this);
        }

        @Override
        public String toString() {
            return "DriverManagerDataSource[" + url.toLowerCase(Locale.ROOT) + "]";
        }
    }
}
