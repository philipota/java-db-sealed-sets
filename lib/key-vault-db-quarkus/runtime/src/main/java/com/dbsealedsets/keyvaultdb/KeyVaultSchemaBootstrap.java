package com.dbsealedsets.keyvaultdb;

import com.dbsealedsets.keyvaultdb.jpa.KeyVaultSchemaMigrator;
import com.dbsealedsets.keyvaultdb.jpa.SchemaManagement;
import io.agroal.api.AgroalDataSource;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.util.Locale;

/**
 * Applies or validates the Liquibase changelog for the configured datasource at
 * startup, according to {@code quarkus.key-vault-db.schema-management}.
 *
 * <p>Ordering: management still runs on {@link StartupEvent}, i.e. after
 * Hibernate has initialized its entity manager factory. Production deployments
 * should therefore either run the changelog out of band while using
 * {@code none} or {@code validate}, or grant DDL rights to the runtime database
 * user and use {@code migrate}.
 */
@ApplicationScoped
public class KeyVaultSchemaBootstrap {

    private static final Logger LOG = Logger.getLogger(KeyVaultSchemaBootstrap.class);

    @Inject
    AgroalDataSource dataSource;

    @Inject
    KeyVaultTableName tableName;

    @Inject
    KeyVaultDbConfig config;

    @ConfigProperty(name = "quarkus.datasource.db-kind", defaultValue = "postgresql")
    String dbKind;

    void onStart(@Observes StartupEvent event) {
        SchemaManagement mode = SchemaManagement.parse(config.schemaManagement());
        LOG.infof("Key Vault DB schema management=%s table=%s",
                mode.name().toLowerCase(Locale.ROOT), tableName.table());
        switch (mode) {
            case NONE -> {
                // The schema is managed entirely out of band.
            }
            case VALIDATE -> KeyVaultSchemaMigrator.validate(dataSource, dbKind, tableName,
                    KeyVaultSchemaMigrator.DEFAULT_CHANGELOG_TABLE);
            case MIGRATE -> KeyVaultSchemaMigrator.migrate(dataSource, dbKind, tableName,
                    KeyVaultSchemaMigrator.DEFAULT_CHANGELOG_TABLE,
                    config.migrationLockWaitSeconds(), config.migrationAttempts());
        }
    }
}
