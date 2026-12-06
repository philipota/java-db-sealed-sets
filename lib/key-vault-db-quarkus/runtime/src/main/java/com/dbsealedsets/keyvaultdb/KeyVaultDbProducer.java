package com.dbsealedsets.keyvaultdb;

import com.dbsealedsets.keyvaultdb.jpa.JpaKeyVaultDb;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/** Exposes the public API as an injectable bean: {@code @Inject KeyVaultDb db}. */
@ApplicationScoped
public class KeyVaultDbProducer {

    @ConfigProperty(name = "quarkus.datasource.db-kind", defaultValue = "postgresql")
    String dbKind;

    /** The JPA implementation is itself an application-scoped bean so its
     *  {@code @Transactional} methods are intercepted. */
    @Produces
    @Singleton
    public KeyVaultDb keyVaultDb(JpaKeyVaultDb jpaKeyVaultDb) {
        return jpaKeyVaultDb;
    }

    @Produces
    @Singleton
    public KeyVaultTableName keyVaultTableName(KeyVaultDbBuildTimeConfig buildTimeConfig) {
        return new KeyVaultTableName(buildTimeConfig.tablePrefix().orElse("kv_"),
                buildTimeConfig.schema().orElse(""), dbKind);
    }
}
