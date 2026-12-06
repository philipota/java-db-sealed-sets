package com.dbsealedsets.keyvaultdb;

import com.dbsealedsets.keyvaultdb.jpa.KeyVaultNamingStrategy;
import io.quarkus.hibernate.orm.runtime.integration.HibernateOrmIntegrationStaticInitListener;
import org.hibernate.boot.Metadata;
import org.hibernate.boot.spi.BootstrapContext;

import java.util.function.BiConsumer;

/**
 * Contributes the prefix-aware Hibernate physical naming strategy to the default
 * persistence unit. Hibernate's naming-strategy setting is build-time
 * configuration, so it is injected through the ORM integration hook instead of a
 * runtime config property.
 *
 * <p>The contributed {@link KeyVaultNamingStrategy} composes with an application
 * strategy: it rewrites only the key-vault table/schema and delegates every other
 * logical name to the strategy configured for Hibernate (or to Hibernate's
 * standard implementation when none is configured).
 *
 * <p>This class lives in the runtime artifact because Quarkus records the
 * listener for static initialization.
 */
public final class KeyVaultNamingStrategyListener
        implements HibernateOrmIntegrationStaticInitListener {

    @Override
    public void contributeBootProperties(BiConsumer<String, Object> properties) {
        properties.accept("hibernate.physical_naming_strategy",
                KeyVaultNamingStrategy.class.getName());
    }

    @Override
    public void onMetadataInitialized(Metadata metadata, BootstrapContext bootstrapContext,
                                      BiConsumer<String, Object> properties) {
        // No metadata changes.
    }
}
