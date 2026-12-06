package com.dbsealedsets.keyvaultdb;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KeyVaultTableNameTest {

    private static final Map<String, Integer> MAX = Map.of(
            "oracle", 30,
            "postgresql", 30,
            "h2", 30,
            "mariadb", 30,
            "mysql", 30,
            "mssql", 30);

    @Test
    void indexSuffixByDialect() {
        assertEquals("kv_secret_sets_oidx",
                new KeyVaultTableName("kv_", "", "oracle").index());
        for (String kind : new String[]{"postgresql", "h2", "mariadb", "mysql", "mssql"}) {
            assertEquals("kv_secret_sets_owner_idx",
                    new KeyVaultTableName("kv_", "", kind).index(), kind);
        }
    }

    @Test
    void maxLengthsByDialect() {
        for (Map.Entry<String, Integer> e : MAX.entrySet()) {
            String kind = e.getKey();
            int max = e.getValue();
            String okPrefix = "a".repeat(max - "secret_sets".length() - 10);
            KeyVaultTableName name = new KeyVaultTableName(okPrefix, "", kind);
            assertTrue(name.table().length() <= max, kind);

            String tooLongPrefix = "a".repeat(max - "secret_sets".length() + 1);
            KeyVaultDbException ex = assertThrows(KeyVaultDbException.class,
                    () -> new KeyVaultTableName(tooLongPrefix, "", kind));
            assertTrue(ex.getMessage().contains(String.valueOf(max)), kind + ": " + ex.getMessage());
        }
    }

    @Test
    void twoArgConstructorDefaults() {
        assertEquals("kv_secret_sets", new KeyVaultTableName("kv_", "").table());
        assertEquals("kv_secret_sets_owner_idx", new KeyVaultTableName("kv_", "").index());
    }

    @Test
    void rejectsInvalidPrefixes() {
        for (String prefix : new String[]{"", null, "1bad", "bad prefix", "a.b", "a;b",
                "bad-prefix", "é_"}) {
            assertThrows(KeyVaultDbException.class,
                    () -> new KeyVaultTableName(prefix, "", "postgresql"));
        }
    }

    @Test
    void rejectsInvalidSchemas() {
        for (String schema : new String[]{" ", "bad schema", "a.b", "a;b", "1bad"}) {
            assertThrows(KeyVaultDbException.class,
                    () -> new KeyVaultTableName("kv_", schema, "postgresql"));
        }
    }

    @Test
    void rejectsUnknownDbKind() {
        KeyVaultDbException ex = assertThrows(KeyVaultDbException.class,
                () -> new KeyVaultTableName("kv_", "", "sqlite"));
        assertEquals(KeyVaultErrorCode.VALIDATION, ex.code());
        assertTrue(ex.getMessage().contains("Unsupported database kind"));
    }

    @Test
    void oracleIndexLengthValidation() {
        KeyVaultDbException ex = assertThrows(KeyVaultDbException.class,
                () -> new KeyVaultTableName("a".repeat(15), "", "oracle"));
        assertTrue(ex.getMessage().toLowerCase().contains("index name"));
    }
}
