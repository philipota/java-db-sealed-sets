package com.dbsealedsets.keyvaultdb.jpa;

import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.config.ConfigProvider;
import org.hibernate.boot.model.naming.Identifier;
import org.hibernate.boot.model.naming.PhysicalNamingStrategy;
import org.hibernate.engine.jdbc.env.spi.JdbcEnvironment;

/**
 * Hibernate physical naming strategy that maps the logical {@code secret_sets}
 * table to the configured physical table.
 *
 * <p>The prefix and schema are read from MicroProfile Config with the same keys
 * as the Quarkus extension:
 * {@code quarkus.key-vault-db.table-prefix} (default {@code kv_}) and
 * {@code quarkus.key-vault-db.schema} (default empty). Other logical names are
 * left untouched, so this strategy can coexist with application entities.
 */
public class KeyVaultNamingStrategy implements PhysicalNamingStrategy {

    public static final String PREFIX_PROPERTY = "quarkus.key-vault-db.table-prefix";
    public static final String SCHEMA_PROPERTY = "quarkus.key-vault-db.schema";
    public static final String DEFAULT_PREFIX = "kv_";
    public static final String DEFAULT_SCHEMA = "";

    private final String tablePrefix;
    private final String schema;

    /** Required by Hibernate; reads the configuration lazily. */
    public KeyVaultNamingStrategy() {
        this(readConfig(PREFIX_PROPERTY, DEFAULT_PREFIX),
                readConfig(SCHEMA_PROPERTY, DEFAULT_SCHEMA));
    }

    public KeyVaultNamingStrategy(String tablePrefix, String schema) {
        this.tablePrefix = tablePrefix == null || tablePrefix.isEmpty()
                ? DEFAULT_PREFIX : tablePrefix;
        this.schema = schema == null ? DEFAULT_SCHEMA : schema;
    }

    @Override
    public Identifier toPhysicalCatalogName(Identifier logicalName, JdbcEnvironment context) {
        return logicalName;
    }

    @Override
    public Identifier toPhysicalSchemaName(Identifier logicalName, JdbcEnvironment context) {
        return logicalName;
    }

    @Override
    public Identifier toPhysicalTableName(Identifier logicalName, JdbcEnvironment context) {
        if (logicalName == null
                || !SecretSetEntity.TABLE.equalsIgnoreCase(logicalName.getCanonicalName())) {
            return logicalName;
        }
        String physical = tablePrefix + SecretSetEntity.TABLE;
        if (!schema.isEmpty()) {
            physical = schema + "." + physical;
        }
        return Identifier.toIdentifier(physical);
    }

    @Override
    public Identifier toPhysicalSequenceName(Identifier logicalName, JdbcEnvironment context) {
        return logicalName;
    }

    @Override
    public Identifier toPhysicalColumnName(Identifier logicalName, JdbcEnvironment context) {
        return logicalName;
    }

    private static String readConfig(String key, String defaultValue) {
        try {
            Config config = ConfigProvider.getConfig();
            return config.getOptionalValue(key, String.class)
                    .filter(value -> !value.isEmpty())
                    .orElseGet(() -> System.getProperty(key, defaultValue));
        } catch (RuntimeException | LinkageError e) {
            // No MicroProfile Config implementation (for example a plain
            // Hibernate unit test): fall back to system properties/defaults.
            return System.getProperty(key, defaultValue);
        }
    }
}
