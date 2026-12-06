package com.dbsealedsets.keyvaultdb.deployment;

import com.dbsealedsets.keyvaultdb.FileKeyProvider;
import com.dbsealedsets.keyvaultdb.KeyVaultDbProducer;
import com.dbsealedsets.keyvaultdb.KeyVaultNamingStrategyListener;
import com.dbsealedsets.keyvaultdb.KeyVaultSchemaBootstrap;
import com.dbsealedsets.keyvaultdb.jpa.JpaKeyVaultDb;
import com.dbsealedsets.keyvaultdb.jpa.SecretSetEntity;
import io.quarkus.arc.deployment.AdditionalBeanBuildItem;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.builditem.FeatureBuildItem;
import io.quarkus.hibernate.orm.deployment.integration.HibernateOrmIntegrationStaticConfiguredBuildItem;
import io.quarkus.hibernate.orm.deployment.spi.AdditionalJpaModelBuildItem;
import io.quarkus.hibernate.orm.runtime.PersistenceUnitUtil;

/** Augmentation steps for the Key Vault DB extension. */
public class KeyVaultDbProcessor {

    private static final String FEATURE = "key-vault-db";

    @BuildStep
    FeatureBuildItem feature() {
        return new FeatureBuildItem(FEATURE);
    }

    /** Runtime beans come from the extension jar; register them explicitly so an
     *  application does not need to index or reference them itself. */
    @BuildStep
    AdditionalBeanBuildItem beans() {
        return AdditionalBeanBuildItem.builder()
                .addBeanClasses(
                        FileKeyProvider.class,
                        JpaKeyVaultDb.class,
                        KeyVaultDbProducer.class,
                        KeyVaultSchemaBootstrap.class)
                .setUnremovable()
                .build();
    }

    /** The entity lives in the separate keyvaultdb-jpa artifact. */
    @BuildStep
    AdditionalJpaModelBuildItem jpaModel() {
        return new AdditionalJpaModelBuildItem(SecretSetEntity.class.getName());
    }

    /**
     * Contributes the prefix-aware physical naming strategy for the default
     * persistence unit. The strategy rewrites only the key-vault table/schema and
     * delegates other names to the application's strategy. The Hibernate ORM
     * naming-strategy setting is build-time configuration, so it is contributed
     * through Hibernate's static-init integration hook rather than a runtime
     * config default.
     */
    @BuildStep
    HibernateOrmIntegrationStaticConfiguredBuildItem namingStrategy() {
        return new HibernateOrmIntegrationStaticConfiguredBuildItem(
                "key-vault-db", PersistenceUnitUtil.DEFAULT_PERSISTENCE_UNIT_NAME)
                .setInitListener(new KeyVaultNamingStrategyListener());
    }
}
