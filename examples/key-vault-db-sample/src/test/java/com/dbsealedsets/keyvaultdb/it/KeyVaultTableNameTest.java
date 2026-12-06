package com.dbsealedsets.keyvaultdb.it;

import org.junit.jupiter.api.Test;
import com.dbsealedsets.keyvaultdb.KeyVaultDbException;
import com.dbsealedsets.keyvaultdb.KeyVaultTableName;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Unit tests for the identifier validation, independent of Quarkus and of a DB. */
class KeyVaultTableNameTest {

    @Test
    void buildsDefaultTableName() {
        KeyVaultTableName name = new KeyVaultTableName("kv_", "");
        assertEquals("kv_secret_sets", name.table());
        assertEquals("kv_secret_sets_owner_idx", name.index());
    }

    @Test
    void buildsSchemaQualifiedTableName() {
        KeyVaultTableName name = new KeyVaultTableName("demo_", "vault");
        assertEquals("vault.demo_secret_sets", name.table());
        assertEquals("demo_secret_sets_owner_idx", name.index());
    }

    @Test
    void acceptsNullSchemaAsDefault() {
        assertEquals("kv_secret_sets", new KeyVaultTableName("kv_", null).table());
    }

    @Test
    void rejectsInvalidPrefixes() {
        for (String prefix : new String[]{"", null, "1bad", "bad prefix", "a.b", "a;b",
                "bad-prefix", "é_"}) {
            assertThrows(KeyVaultDbException.class,
                    () -> new KeyVaultTableName(prefix, ""),
                    "prefix must be rejected: " + prefix);
        }
    }

    @Test
    void rejectsInvalidSchemas() {
        for (String schema : new String[]{" ", "bad schema", "a.b", "a;b", "1bad"}) {
            assertThrows(KeyVaultDbException.class,
                    () -> new KeyVaultTableName("kv_", schema),
                    "schema must be rejected: " + schema);
        }
    }

    @Test
    void rejectsIdentifiersLongerThanThePortableLimit() {
        int max = KeyVaultTableName.MAX_IDENTIFIER_LENGTH;

        String tooLongSchema = "a".repeat(max + 1);
        KeyVaultDbException schemaError = assertThrows(KeyVaultDbException.class,
                () -> new KeyVaultTableName("kv_", tooLongSchema));
        assertTrue(schemaError.getMessage().contains(String.valueOf(max)),
                schemaError.getMessage());

        // A prefix that fits the limit can still push the table name over it.
        String longPrefix = "p".repeat(max - "secret_sets".length() + 1);
        KeyVaultDbException tableError = assertThrows(KeyVaultDbException.class,
                () -> new KeyVaultTableName(longPrefix, ""));
        assertTrue(tableError.getMessage().toLowerCase().contains("table name"),
                tableError.getMessage());
    }
}
