package com.dbsealedsets.keyvaultdb.it;

import io.quarkus.test.junit.QuarkusTestProfile;

import java.util.Map;

/**
 * Points schema management at a named {@code migration} datasource. The named
 * datasource deliberately mirrors the default test datasource exactly, so the
 * migration creates the table in the same H2 database that Hibernate validates
 * against. If the two URLs diverged, Hibernate's {@code generation=validate}
 * would fail on the missing table.
 */
public class MigrationDatasourceProfile implements QuarkusTestProfile {

    @Override
    public Map<String, String> getConfigOverrides() {
        return Map.of(
                "quarkus.datasource.migration.db-kind", "h2",
                "quarkus.datasource.migration.jdbc.url", "jdbc:h2:mem:kv;DB_CLOSE_DELAY=-1",
                "quarkus.datasource.migration.username", "sa",
                "quarkus.datasource.migration.password", "",
                "quarkus.key-vault-db.migration-datasource", "migration",
                "quarkus.key-vault-db.schema-management", "migrate",
                "quarkus.hibernate-orm.database.generation", "validate");
    }
}
