package com.dbsealedsets.keyvaultdb.it;

import com.dbsealedsets.keyvaultdb.KeyVaultDb;
import com.dbsealedsets.keyvaultdb.KeyVaultDbException;
import com.dbsealedsets.keyvaultdb.KeyVaultLimits;
import com.dbsealedsets.keyvaultdb.SecretSetInfo;
import com.dbsealedsets.keyvaultdb.UuidV7;
import io.agroal.api.AgroalDataSource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
class KeyVaultDbTest {

    @Inject
    KeyVaultDb db;

    @Inject
    KeyVaultDbItApp app;

    @Inject
    AgroalDataSource dataSource;

    private final List<UUID> createdOwners = new ArrayList<>();

    /** A fresh owner per test method; its rows are removed in {@link #deleteCreatedSets()}. */
    private UUID newOwner() {
        UUID owner = UuidV7.generate();
        createdOwners.add(owner);
        return owner;
    }

    @AfterEach
    void deleteCreatedSets() {
        for (UUID owner : createdOwners) {
            try {
                for (SecretSetInfo info : listAll(owner)) {
                    db.deleteSet(owner, info.id());
                }
            } catch (Exception ignored) {
                // Best effort: a failed assertion must still be the reported failure.
            }
        }
    }

    @Test
    void createsConfiguredTableWithPortableColumnTypes() throws SQLException {
        assertTrue(tableExists("kv_secret_sets"),
                "the default table prefix must create kv_secret_sets");
        assertFalse(tableExists("secret_sets"),
                "the library must no longer create an unprefixed legacy table");

        Map<String, String> columns = columnTypes("kv_secret_sets");
        String idType = columns.get("id");
        String ownerType = columns.get("owner_id");
        assertNotNull(idType, "id column must exist");
        assertNotNull(ownerType, "owner_id column must exist");
        assertTrue(idType.toLowerCase(Locale.ROOT).contains("char"),
                "id must be stored as text, got " + idType);
        assertTrue(ownerType.toLowerCase(Locale.ROOT).contains("char"),
                "owner_id must be stored as text, got " + ownerType);
        assertNotNull(columns.get("encrypted_blob"));
        assertNotNull(columns.get("key_version"));
        assertNotNull(columns.get("version"));
    }

    @Test
    void createsAndReadsEncryptedSet() {
        UUID owner = newOwner();
        Map<String, String> secrets = Map.of("user", "alice", "password", "s3cr3t");

        UUID setId = db.createSet(owner, "db-password", secrets);

        assertEquals(7, setId.version(), "set ids must be UUIDv7");
        assertEquals(secrets, db.readSet(owner, setId));
        List<SecretSetInfo> info = listAll(owner);
        assertEquals(1, info.size());
        assertEquals(setId, info.get(0).id());
        assertEquals("db-password", info.get(0).name());
        assertEquals(1, info.get(0).keyVersion());
        assertNotNull(info.get(0).createdAt());
        assertNotNull(info.get(0).updatedAt());
    }

    @Test
    void anotherOwnerCannotReadOrModify() {
        UUID owner = newOwner();
        UUID other = UuidV7.generate();
        UUID setId = db.createSet(owner, "owner-only", Map.of("key", "value"));

        assertThrows(KeyVaultDbException.class, () -> db.readSet(other, setId));
        assertThrows(KeyVaultDbException.class, () -> db.updateSet(other, setId, Map.of("key", "stolen")));
        assertThrows(KeyVaultDbException.class, () -> db.updateEntry(other, setId, "key", "stolen"));
        assertThrows(KeyVaultDbException.class, () -> db.deleteSet(other, setId));
        assertTrue(listAll(other).isEmpty());
        assertEquals(Map.of("key", "value"), db.readSet(owner, setId));
    }

    @Test
    void updatesEntriesAndWholeSet() {
        UUID owner = newOwner();
        UUID setId = db.createSet(owner, "mutable", Map.of("a", "1", "b", "2"));

        db.updateEntry(owner, setId, "a", "3");
        db.updateEntry(owner, setId, "c", "4");
        assertEquals(Map.of("a", "3", "b", "2", "c", "4"), db.readSet(owner, setId));

        db.deleteEntry(owner, setId, "b");
        db.deleteEntry(owner, setId, "missing");
        assertEquals(Map.of("a", "3", "c", "4"), db.readSet(owner, setId));

        db.updateSet(owner, setId, Map.of("only", "one"));
        assertEquals(Map.of("only", "one"), db.readSet(owner, setId));
        assertFalse(db.readSet(owner, setId).containsKey("a"));
    }

    @Test
    void concurrentEntryUpdatesDoNotLoseChanges() throws Exception {
        UUID owner = newOwner();
        UUID setId = db.createSet(owner, "concurrent", Map.of("base", "0"));

        int workers = 5;
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        CountDownLatch ready = new CountDownLatch(workers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < workers; i++) {
                int index = i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    db.updateEntry(owner, setId, "k" + index, "v" + index);
                    return null;
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS), "workers did not start");
            start.countDown();
            for (Future<?> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        Map<String, String> expected = new HashMap<>();
        expected.put("base", "0");
        for (int i = 0; i < workers; i++) {
            expected.put("k" + i, "v" + i);
        }
        assertEquals(expected, db.readSet(owner, setId),
                "each concurrent entry update must survive (no lost update)");
    }

    @Test
    void deletesSet() {
        UUID owner = newOwner();
        UUID setId = db.createSet(owner, "temporary", Map.of("k", "v"));

        db.deleteSet(owner, setId);

        assertThrows(KeyVaultDbException.class, () -> db.readSet(owner, setId));
        assertTrue(listAll(owner).isEmpty());
    }

    @Test
    void applicationCodeCanInjectTheApi() {
        UUID owner = newOwner();
        assertEquals(Map.of("token", "abc"), app.storeAndRead(owner, "from-app", Map.of("token", "abc")));
    }

    /** Pages through the bounded listing API until a short page. */
    private List<SecretSetInfo> listAll(UUID owner) {
        List<SecretSetInfo> out = new ArrayList<>();
        int offset = 0;
        while (true) {
            List<SecretSetInfo> page = db.listSets(owner, offset, KeyVaultLimits.MAX_PAGE_SIZE);
            out.addAll(page);
            if (page.size() < KeyVaultLimits.MAX_PAGE_SIZE) {
                return out;
            }
            offset += page.size();
        }
    }

    private boolean tableExists(String table) throws SQLException {
        // JDBC metadata is portable across H2, PostgreSQL, MariaDB/MySQL,
        // SQL Server and Oracle (information_schema is not).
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

    private Map<String, String> columnTypes(String table) throws SQLException {
        Map<String, String> types = new LinkedHashMap<>();
        try (Connection connection = dataSource.getConnection();
             ResultSet result = connection.getMetaData().getColumns(null, null, null, null)) {
            while (result.next()) {
                if (table.equalsIgnoreCase(result.getString("TABLE_NAME"))) {
                    types.put(result.getString("COLUMN_NAME").toLowerCase(Locale.ROOT),
                            result.getString("TYPE_NAME"));
                }
            }
        }
        return types;
    }
}
