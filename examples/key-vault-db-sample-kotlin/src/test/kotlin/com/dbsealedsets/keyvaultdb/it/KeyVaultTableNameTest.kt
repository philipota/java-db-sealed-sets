package com.dbsealedsets.keyvaultdb.it

import com.dbsealedsets.keyvaultdb.KeyVaultDbException
import com.dbsealedsets.keyvaultdb.KeyVaultTableName
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Unit tests for the identifier validation, independent of Quarkus and of a DB. */
class KeyVaultTableNameTest {

    @Test
    fun buildsDefaultTableName() {
        val name = KeyVaultTableName("kv_", "")
        assertEquals("kv_secret_sets", name.table())
        assertEquals("kv_secret_sets_owner_idx", name.index())
    }

    @Test
    fun buildsSchemaQualifiedTableName() {
        val name = KeyVaultTableName("demo_", "vault")
        assertEquals("vault.demo_secret_sets", name.table())
        assertEquals("demo_secret_sets_owner_idx", name.index())
    }

    @Test
    fun acceptsNullSchemaAsDefault() {
        assertEquals("kv_secret_sets", KeyVaultTableName("kv_", null).table())
    }

    @Test
    fun rejectsInvalidPrefixes() {
        val prefixes = listOf("", null, "1bad", "bad prefix", "a.b", "a;b", "bad-prefix", "é_")
        for (prefix in prefixes) {
            assertThrows(KeyVaultDbException::class.java,
                { KeyVaultTableName(prefix, "") },
                "prefix must be rejected: $prefix")
        }
    }

    @Test
    fun rejectsInvalidSchemas() {
        val schemas = listOf(" ", "bad schema", "a.b", "a;b", "1bad")
        for (schema in schemas) {
            assertThrows(KeyVaultDbException::class.java,
                { KeyVaultTableName("kv_", schema) },
                "schema must be rejected: $schema")
        }
    }

    @Test
    fun rejectsIdentifiersLongerThanThePortableLimit() {
        val max = KeyVaultTableName.MAX_IDENTIFIER_LENGTH

        val tooLongSchema = "a".repeat(max + 1)
        val schemaError = assertThrows(KeyVaultDbException::class.java) {
            KeyVaultTableName("kv_", tooLongSchema)
        }
        assertTrue(schemaError.message!!.contains(max.toString()))

        // A prefix that fits the limit can still push the table name over it.
        val longPrefix = "p".repeat(max - "secret_sets".length + 1)
        val tableError = assertThrows(KeyVaultDbException::class.java) {
            KeyVaultTableName(longPrefix, "")
        }
        assertTrue(tableError.message!!.lowercase().contains("table name"))
    }
}
