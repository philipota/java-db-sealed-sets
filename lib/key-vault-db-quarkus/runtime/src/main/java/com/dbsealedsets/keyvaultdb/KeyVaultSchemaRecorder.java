package com.dbsealedsets.keyvaultdb;

import com.dbsealedsets.keyvaultdb.jpa.KeyVaultSchemaMigrator;
import com.dbsealedsets.keyvaultdb.jpa.SchemaManagement;
import io.agroal.api.AgroalDataSource;
import io.quarkus.arc.Arc;
import io.quarkus.arc.InstanceHandle;
import io.quarkus.runtime.annotations.Recorder;
import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.config.ConfigProvider;
import org.jboss.logging.Logger;

import java.util.Locale;

/**
 * Runtime-init recorder that applies or validates the Key Vault DB schema
 * before Hibernate ORM starts its persistence units.
 *
 * <p>The deployment module records this method at {@code RUNTIME_INIT} and
 * publishes a {@code JdbcDataSourceSchemaReadyBuildItem}. Hibernate ORM's
 * {@code startPersistenceUnits} step consumes that item, so the migration runs
 * first even when the application validates its Hibernate schema
 * ({@code quarkus.hibernate-orm.database.generation=validate}). This is the
 * same ordering mechanism Quarkus itself uses for Flyway and Liquibase.
 *
 * <p>Runtime configuration is read through {@link ConfigProvider}; the physical
 * table prefix, schema and database kind are fixed at build time and passed in
 * by the deployment module so the migrator targets exactly the same physical
 * table as Hibernate metadata. No key material or SQL is ever logged.
 */
@Recorder
public class KeyVaultSchemaRecorder {

    private static final Logger LOG = Logger.getLogger(KeyVaultSchemaRecorder.class);

    static final String SCHEMA_MANAGEMENT_PROPERTY = "quarkus.key-vault-db.schema-management";
    static final String LOCK_WAIT_PROPERTY = "quarkus.key-vault-db.migration-lock-wait-seconds";
    static final String ATTEMPTS_PROPERTY = "quarkus.key-vault-db.migration-attempts";

    /**
     * Runs schema management according to the runtime configuration.
     *
     * @param dbKind      datasource kind fixed at build time
     * @param tablePrefix physical table prefix fixed at build time
     * @param schema      optional schema fixed at build time
     * @throws KeyVaultDbException with {@code SCHEMA} for an invalid/outdated
     *                             schema in {@code validate} mode and
     *                             {@code TRANSIENT} when migration or datasource
     *                             resolution fails
     */
    public void manageSchema(String dbKind, String tablePrefix, String schema) {
        Config config = ConfigProvider.getConfig();
        SchemaManagement mode = SchemaManagement.parse(
                config.getOptionalValue(SCHEMA_MANAGEMENT_PROPERTY, String.class).orElse("validate"));
        int lockWaitSeconds = config
                .getOptionalValue(LOCK_WAIT_PROPERTY, Integer.class)
                .orElse(KeyVaultSchemaMigrator.DEFAULT_LOCK_WAIT_SECONDS);
        int attempts = config
                .getOptionalValue(ATTEMPTS_PROPERTY, Integer.class)
                .orElse(KeyVaultSchemaMigrator.DEFAULT_ATTEMPTS);

        KeyVaultTableName table = new KeyVaultTableName(tablePrefix, schema, dbKind);
        LOG.infof("Key Vault DB schema management=%s table=%s",
                mode.name().toLowerCase(Locale.ROOT), table.table());

        if (mode == SchemaManagement.NONE) {
            return;
        }

        AgroalDataSource dataSource = resolveDataSource();
        switch (mode) {
            case VALIDATE -> KeyVaultSchemaMigrator.validate(dataSource, dbKind, table,
                    KeyVaultSchemaMigrator.DEFAULT_CHANGELOG_TABLE);
            case MIGRATE -> KeyVaultSchemaMigrator.migrate(dataSource, dbKind, table,
                    KeyVaultSchemaMigrator.DEFAULT_CHANGELOG_TABLE, lockWaitSeconds, attempts);
        }
    }

    private static AgroalDataSource resolveDataSource() {
        try {
            InstanceHandle<AgroalDataSource> handle = Arc.container().instance(AgroalDataSource.class);
            if (!handle.isAvailable()) {
                throw new KeyVaultDbException(KeyVaultErrorCode.TRANSIENT,
                        "Key Vault DB datasource is not available");
            }
            return handle.get();
        } catch (KeyVaultDbException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new KeyVaultDbException(KeyVaultErrorCode.TRANSIENT,
                    "Key Vault DB datasource is not available", e);
        }
    }
}
