package com.dbsealedsets.keyvaultdb.it;

import com.dbsealedsets.keyvaultdb.KeyVaultDb;
import com.dbsealedsets.keyvaultdb.KeyVaultTableName;
import com.dbsealedsets.keyvaultdb.UuidV7;
import io.agroal.api.AgroalDataSource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

@QuarkusTest
@TestProfile(PrefixTestProfile.class)
class KeyVaultDbPrefixTest {

    @Inject
    KeyVaultDb db;

    @Inject
    KeyVaultTableName tableName;

    @Inject
    AgroalDataSource dataSource;

    private UUID owner;
    private UUID setId;

    @AfterEach
    void cleanup() {
        if (setId == null) {
            return;
        }
        try {
            db.deleteSet(owner, setId);
        } catch (Exception ignored) {
            // Best effort: a failed assertion must still be the reported failure.
        }
    }

    @Test
    void storesDataInTheConfiguredPrefixedTable() throws Exception {
        assertEquals("demo_secret_sets", tableName.table());

        owner = UuidV7.generate();
        setId = db.createSet(owner, "custom-prefix", Map.of("token", "abc"));

        assertEquals(Map.of("token", "abc"), db.readSet(owner, setId));
        assertEquals(1, countRows(setId, owner),
                "the row must be stored in demo_secret_sets");
        assertEquals(0, countRowsInDefaultTable(setId, owner),
                "the default kv_ table must not be used under a custom prefix");
    }

    private int countRows(UUID setId, UUID owner) throws Exception {
        return count("SELECT COUNT(*) FROM demo_secret_sets WHERE id = ? AND owner_id = ?",
                setId, owner);
    }

    private int countRowsInDefaultTable(UUID setId, UUID owner) throws Exception {
        if (!tableExists("kv_secret_sets")) {
            // On a fresh database the default table may not exist at all: that is
            // exactly the expected outcome, not a test failure.
            return 0;
        }
        String sql = "SELECT COUNT(*) FROM kv_secret_sets WHERE id = ? AND owner_id = ?";
        return count(sql, setId, owner);
    }

    private boolean tableExists(String table) throws Exception {
        // Portable JDBC metadata lookup (Oracle has no information_schema).
        try (Connection connection = dataSource.getConnection();
             ResultSet result = connection.getMetaData()
                     .getTables(null, null, null, new String[]{"TABLE"})) {
            while (result.next()) {
                if (table.equalsIgnoreCase(result.getString("TABLE_NAME"))) {
                    return true;
                }
            }
            return false;
        }
    }

    private int count(String sql, UUID setId, UUID owner) throws Exception {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, setId.toString());
            statement.setString(2, owner.toString());
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getInt(1) : 0;
            }
        }
    }
}
