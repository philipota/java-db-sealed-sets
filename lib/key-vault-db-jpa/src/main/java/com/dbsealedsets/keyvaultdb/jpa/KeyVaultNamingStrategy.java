package com.dbsealedsets.keyvaultdb.jpa;

import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.config.ConfigProvider;
import org.hibernate.boot.model.naming.Identifier;
import org.hibernate.boot.model.naming.PhysicalNamingStrategy;
import org.hibernate.boot.model.naming.PhysicalNamingStrategyStandardImpl;
import org.hibernate.engine.jdbc.env.spi.JdbcEnvironment;

/**
 * Hibernate physical naming strategy that maps the logical {@code secret_sets}
 * table to the configured physical table and schema.
 *
 * <p>The prefix and schema are read from MicroProfile Config with the same keys
 * as the Quarkus extension:
 * {@code quarkus.key-vault-db.table-prefix} (default {@code kv_}) and
 * {@code quarkus.key-vault-db.schema} (default empty). Both are build-time-fixed
 * in the extension because Hibernate bakes the physical name into its metadata.
 *
 * <p>This strategy composes with the application's naming strategy instead of
 * replacing it. The no-arg constructor resolves a delegate from
 * {@code quarkus.hibernate-orm.physical-naming-strategy}, falling back to the
 * system property {@code hibernate.physical_naming_strategy} and then to
 * {@link PhysicalNamingStrategyStandardImpl}. Only the key-vault table and
 * schema are rewritten; every other logical name is passed to the delegate
 * unchanged, so application entities keep their own physical names.
 */
public class KeyVaultNamingStrategy implements PhysicalNamingStrategy {

    public static final String PREFIX_PROPERTY = "quarkus.key-vault-db.table-prefix";
    public static final String SCHEMA_PROPERTY = "quarkus.key-vault-db.schema";
    public static final String DELEGATE_PROPERTY = "quarkus.hibernate-orm.physical-naming-strategy";
    public static final String HIBERNATE_DELEGATE_PROPERTY = "hibernate.physical_naming_strategy";
    public static final String DEFAULT_PREFIX = "kv_";
    public static final String DEFAULT_SCHEMA = "";

    private final String tablePrefix;
    private final String schema;
    private final PhysicalNamingStrategy delegate;

    /** Required by Hibernate; reads the configuration and resolves the delegate. */
    public KeyVaultNamingStrategy() {
        this(readConfig(PREFIX_PROPERTY, DEFAULT_PREFIX),
                readConfig(SCHEMA_PROPERTY, DEFAULT_SCHEMA),
                resolveDelegate());
    }

    /** Uses the standard naming strategy for every non-key-vault name. */
    public KeyVaultNamingStrategy(String tablePrefix, String schema) {
        this(tablePrefix, schema, new PhysicalNamingStrategyStandardImpl());
    }

    /**
     * Composes this strategy with an application {@code delegate}.
     *
     * @param tablePrefix prefix of the physical key-vault table
     * @param schema      optional physical schema for the key-vault table
     * @param delegate    application naming strategy for all other names; never a
     *                    {@link KeyVaultNamingStrategy} (that would recurse)
     */
    public KeyVaultNamingStrategy(String tablePrefix, String schema, PhysicalNamingStrategy delegate) {
        this.tablePrefix = tablePrefix == null || tablePrefix.isEmpty()
                ? DEFAULT_PREFIX : tablePrefix;
        this.schema = schema == null ? DEFAULT_SCHEMA : schema;
        if (delegate instanceof KeyVaultNamingStrategy) {
            throw new IllegalStateException(
                    "The Key Vault DB naming strategy cannot delegate to itself; configure a different"
                            + " application physical naming strategy");
        }
        this.delegate = delegate == null ? new PhysicalNamingStrategyStandardImpl() : delegate;
    }

    @Override
    public Identifier toPhysicalCatalogName(Identifier logicalName, JdbcEnvironment context) {
        return delegate.toPhysicalCatalogName(logicalName, context);
    }

    @Override
    public Identifier toPhysicalSchemaName(Identifier logicalName, JdbcEnvironment context) {
        if (schema.isEmpty()) {
            return delegate.toPhysicalSchemaName(logicalName, context);
        }
        return Identifier.toIdentifier(schema);
    }

    @Override
    public Identifier toPhysicalTableName(Identifier logicalName, JdbcEnvironment context) {
        if (logicalName == null
                || !SecretSetEntity.TABLE.equalsIgnoreCase(logicalName.getCanonicalName())) {
            return delegate.toPhysicalTableName(logicalName, context);
        }
        return Identifier.toIdentifier(tablePrefix + SecretSetEntity.TABLE);
    }

    @Override
    public Identifier toPhysicalSequenceName(Identifier logicalName, JdbcEnvironment context) {
        return delegate.toPhysicalSequenceName(logicalName, context);
    }

    @Override
    public Identifier toPhysicalColumnName(Identifier logicalName, JdbcEnvironment context) {
        return delegate.toPhysicalColumnName(logicalName, context);
    }

    private static PhysicalNamingStrategy resolveDelegate() {
        String configured = readConfigOptional(DELEGATE_PROPERTY);
        if (configured == null) {
            configured = System.getProperty(HIBERNATE_DELEGATE_PROPERTY);
        }
        if (configured == null || configured.isBlank()
                || KeyVaultNamingStrategy.class.getName().equals(configured.trim())) {
            return new PhysicalNamingStrategyStandardImpl();
        }
        String className = configured.trim();
        try {
            ClassLoader loader = Thread.currentThread().getContextClassLoader();
            if (loader == null) {
                loader = KeyVaultNamingStrategy.class.getClassLoader();
            }
            Class<?> type = Class.forName(className, true, loader);
            if (KeyVaultNamingStrategy.class.isAssignableFrom(type)) {
                throw new IllegalStateException(
                        "The configured physical naming strategy must not be a Key Vault DB naming"
                                + " strategy; configure a different application strategy");
            }
            if (!PhysicalNamingStrategy.class.isAssignableFrom(type)) {
                throw new IllegalStateException("The configured physical naming strategy '"
                        + className + "' does not implement " + PhysicalNamingStrategy.class.getName());
            }
            return (PhysicalNamingStrategy) type.getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException | LinkageError e) {
            throw new IllegalStateException("Cannot instantiate the configured physical naming strategy '"
                    + className + "': it needs an accessible no-arg constructor", e);
        }
    }

    private static String readConfigOptional(String key) {
        try {
            Config config = ConfigProvider.getConfig();
            return config.getOptionalValue(key, String.class).orElse(null);
        } catch (RuntimeException | LinkageError e) {
            // No MicroProfile Config implementation (for example a plain
            // Hibernate unit test): fall back to system properties/defaults.
            return null;
        }
    }

    private static String readConfig(String key, String defaultValue) {
        String value = readConfigOptional(key);
        if (value != null && !value.isEmpty()) {
            return value;
        }
        return System.getProperty(key, defaultValue);
    }
}
