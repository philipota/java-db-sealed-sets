package com.dbsealedsets.keyvaultdb.deployment;

import com.dbsealedsets.keyvaultdb.FileKeyProvider;
import com.dbsealedsets.keyvaultdb.KeyVaultDbBuildTimeConfig;
import com.dbsealedsets.keyvaultdb.KeyVaultDbProducer;
import com.dbsealedsets.keyvaultdb.KeyVaultNamingStrategyListener;
import com.dbsealedsets.keyvaultdb.KeyVaultSchemaRecorder;
import com.dbsealedsets.keyvaultdb.jpa.JpaKeyVaultDb;
import com.dbsealedsets.keyvaultdb.jpa.SecretSetEntity;
import io.quarkus.agroal.spi.JdbcDataSourceBuildItem;
import io.quarkus.agroal.spi.JdbcDataSourceSchemaReadyBuildItem;
import io.quarkus.arc.deployment.AdditionalBeanBuildItem;
import io.quarkus.arc.deployment.BeanContainerBuildItem;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.annotations.Consume;
import io.quarkus.deployment.annotations.ExecutionTime;
import io.quarkus.deployment.annotations.Record;
import io.quarkus.deployment.builditem.FeatureBuildItem;
import io.quarkus.hibernate.orm.deployment.integration.HibernateOrmIntegrationStaticConfiguredBuildItem;
import io.quarkus.hibernate.orm.deployment.spi.AdditionalJpaModelBuildItem;
import io.quarkus.hibernate.orm.runtime.PersistenceUnitUtil;

import java.util.List;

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
                        KeyVaultDbProducer.class)
                .setUnremovable()
                .build();
    }

    /**
     * Applies or validates the Key Vault DB schema at runtime init, before
     * Hibernate ORM starts its persistence units.
     *
     * <p>Quarkus orders runtime-init build steps by their build-item
     * dependencies. Producing {@link JdbcDataSourceSchemaReadyBuildItem} makes
     * Hibernate ORM's {@code startPersistenceUnits} step (which consumes every
     * such item) run afterwards; consuming {@link BeanContainerBuildItem}
     * guarantees the Arc container and the datasource bean exist when the
     * recorder executes. Flyway and Liquibase use the same mechanism. This is
     * what makes {@code quarkus.hibernate-orm.database.generation=validate}
     * work against a fresh database.
     */
    @BuildStep
    @Record(ExecutionTime.RUNTIME_INIT)
    @Consume(BeanContainerBuildItem.class)
    JdbcDataSourceSchemaReadyBuildItem manageSchema(
            KeyVaultSchemaRecorder recorder,
            KeyVaultDbBuildTimeConfig buildTimeConfig,
            List<JdbcDataSourceBuildItem> dataSources) {
        JdbcDataSourceBuildItem datasource = dataSources.stream()
                .filter(JdbcDataSourceBuildItem::isDefault)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "Key Vault DB requires a default datasource"));
        recorder.manageSchema(
                datasource.getDbKind(),
                buildTimeConfig.tablePrefix().orElse("kv_"),
                buildTimeConfig.schema().orElse(""));
        return new JdbcDataSourceSchemaReadyBuildItem(List.of(datasource.getName()));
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
