package com.dbsealedsets.keyvaultdb.it;

import com.dbsealedsets.keyvaultdb.KeyVaultDb;
import com.dbsealedsets.keyvaultdb.UuidV7;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Proves that schema management can run through the named migration
 * datasource while Hibernate validates through the runtime/default one, both
 * targeting the same physical database.
 */
@QuarkusTest
@TestProfile(MigrationDatasourceProfile.class)
class MigrationDatasourceTest {

    @Inject
    KeyVaultDb db;

    @Test
    void createsAndReadsThroughTheMigrationDatasourceConfiguration() {
        UUID owner = UuidV7.generate();
        Map<String, String> secrets = Map.of("token", "abc");

        UUID setId = db.createSet(owner, "named-migration", secrets);

        assertEquals(secrets, db.readSet(owner, setId));
        db.deleteSet(owner, setId);
    }
}
