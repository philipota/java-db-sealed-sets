package com.dbsealedsets.keyvaultdb;

import com.dbsealedsets.keyvaultdb.jpa.KeyVaultSchemaMigrator;
import io.agroal.api.AgroalDataSource;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/** Runs the Liquibase migrations for the configured datasource at startup. */
@ApplicationScoped
public class KeyVaultSchemaBootstrap {

    @Inject
    AgroalDataSource dataSource;

    @Inject
    KeyVaultTableName tableName;

    @ConfigProperty(name = "quarkus.datasource.db-kind", defaultValue = "postgresql")
    String dbKind;

    void onStart(@Observes StartupEvent event) {
        KeyVaultSchemaMigrator.migrate(dataSource, dbKind, tableName,
                KeyVaultSchemaMigrator.DEFAULT_CHANGELOG_TABLE);
    }
}
