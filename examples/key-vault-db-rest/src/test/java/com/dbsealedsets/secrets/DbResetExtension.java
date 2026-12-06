package com.dbsealedsets.secrets;

import io.agroal.api.AgroalDataSource;
import io.quarkus.arc.Arc;
import io.quarkus.test.junit.callback.QuarkusTestBeforeEachCallback;
import io.quarkus.test.junit.callback.QuarkusTestMethodContext;
import org.eclipse.microprofile.config.ConfigProvider;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/**
 * Gives every REST test its own data space by truncating the application and
 * key-vault tables before the test runs.
 *
 * <p>All statements are plain {@code TRUNCATE TABLE} statements, which are
 * portable across H2, PostgreSQL, MySQL/MariaDB, SQL Server and Oracle. A table
 * that does not exist yet (for example on the very first run) is skipped; any
 * other SQL failure is propagated so it cannot hide a broken reset.
 *
 * <p>JUnit instantiates class-level extensions in the application class loader,
 * while Quarkus runs the test in its own runtime class loader. The reset is
 * therefore also exposed as a {@link QuarkusTestBeforeEachCallback}: Quarkus
 * invokes that copy inside the runtime class loader, where
 * {@code Arc.container()} is the running application.
 */
public final class DbResetExtension implements BeforeEachCallback, QuarkusTestBeforeEachCallback {

    private static final String TABLE_PREFIX_PROPERTY = "quarkus.key-vault-db.table-prefix";
    private static final String SCHEMA_PROPERTY = "quarkus.key-vault-db.schema";
    private static final String DEFAULT_TABLE_PREFIX = "kv_";

    @Override
    public void beforeEach(ExtensionContext context) {
        // This copy lives in the application class loader; the Quarkus callback
        // below performs the reset from inside the runtime class loader.
        if (Arc.container() == null) {
            return;
        }
        try {
            reset();
        } catch (SQLException e) {
            throw new IllegalStateException("could not reset the test data space", e);
        }
    }

    @Override
    public void beforeEach(QuarkusTestMethodContext context) {
        try {
            reset();
        } catch (SQLException e) {
            throw new IllegalStateException("could not reset the test data space", e);
        }
    }

    private static void reset() throws SQLException {
        AgroalDataSource dataSource = Arc.container().instance(AgroalDataSource.class).get();
        String schema = ConfigProvider.getConfig()
                .getOptionalValue(SCHEMA_PROPERTY, String.class)
                .orElse("")
                .trim();
        String prefix = ConfigProvider.getConfig()
                .getOptionalValue(TABLE_PREFIX_PROPERTY, String.class)
                .orElse(DEFAULT_TABLE_PREFIX);

        String qualifiedPrefix = schema.isEmpty() ? "" : schema + ".";
        List<String> tables = List.of(
                qualifiedPrefix + "rate_limit_counters",
                qualifiedPrefix + "owner_refresh_tokens",
                qualifiedPrefix + "revoked_tokens",
                qualifiedPrefix + "token_revocation_state",
                qualifiedPrefix + "audit_log",
                qualifiedPrefix + "owners",
                qualifiedPrefix + prefix + "secret_sets");

        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(true);
            for (String table : tables) {
                truncate(connection, table);
            }
        }
    }

    private static void truncate(Connection connection, String table) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("TRUNCATE TABLE " + table);
        } catch (SQLException e) {
            if (!isTableMissing(e)) {
                throw e;
            }
        }
    }

    /**
     * Recognises only "table not found" errors. SQL Server reports S0002,
     * H2/PostgreSQL/MySQL/MariaDB use the standard 42S02/42P01 states, and
     * Oracle reports ORA-00942 with a generic 42000 state.
     */
    private static boolean isTableMissing(SQLException e) {
        String state = e.getSQLState();
        return "42S02".equalsIgnoreCase(state)
                || "42P01".equalsIgnoreCase(state)
                || "S0002".equalsIgnoreCase(state)
                || e.getErrorCode() == 942;
    }
}
