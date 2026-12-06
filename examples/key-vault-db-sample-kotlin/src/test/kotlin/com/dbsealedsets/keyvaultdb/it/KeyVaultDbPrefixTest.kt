package com.dbsealedsets.keyvaultdb.it

import com.dbsealedsets.keyvaultdb.KeyVaultDb
import com.dbsealedsets.keyvaultdb.KeyVaultTableName
import com.dbsealedsets.keyvaultdb.UuidV7
import io.agroal.api.AgroalDataSource
import io.quarkus.test.junit.QuarkusTest
import io.quarkus.test.junit.TestProfile
import jakarta.inject.Inject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.UUID

@QuarkusTest
@TestProfile(PrefixTestProfile::class)
class KeyVaultDbPrefixTest {

    @Inject
    lateinit var db: KeyVaultDb

    @Inject
    lateinit var tableName: KeyVaultTableName

    @Inject
    lateinit var dataSource: AgroalDataSource

    private var owner: UUID? = null
    private var setId: UUID? = null

    @AfterEach
    fun cleanup() {
        val currentOwner = owner ?: return
        val currentSet = setId ?: return
        runCatching { db.deleteSet(currentOwner, currentSet) }
    }

    @Test
    fun storesDataInTheConfiguredPrefixedTable() {
        assertEquals("demo_secret_sets", tableName.table())

        val owner = UuidV7.generate()
        val setId = db.createSet(owner, "custom-prefix", mapOf("token" to "abc"))
        this.owner = owner
        this.setId = setId

        assertEquals(mapOf("token" to "abc"), db.readSet(owner, setId))
        assertEquals(1, countRows(setId, owner),
            "the row must be stored in demo_secret_sets")
        assertEquals(0, countRowsInDefaultTable(setId, owner),
            "the default kv_ table must not be used under a custom prefix")
    }

    private fun countRows(setId: UUID, owner: UUID): Int =
        count("SELECT COUNT(*) FROM demo_secret_sets WHERE id = ? AND owner_id = ?", setId, owner)

    private fun countRowsInDefaultTable(setId: UUID, owner: UUID): Int {
        if (!tableExists("kv_secret_sets")) {
            // On a fresh database the default table may not exist at all: that is
            // exactly the expected outcome, not a test failure.
            return 0
        }
        return count("SELECT COUNT(*) FROM kv_secret_sets WHERE id = ? AND owner_id = ?", setId, owner)
    }

    private fun tableExists(table: String): Boolean {
        val sql = "SELECT COUNT(*) FROM information_schema.tables WHERE LOWER(table_name) = LOWER(?)"
        dataSource.connection.use { connection ->
            connection.prepareStatement(sql).use { statement ->
                statement.setString(1, table)
                statement.executeQuery().use { result ->
                    return result.next() && result.getInt(1) > 0
                }
            }
        }
    }

    private fun count(sql: String, setId: UUID, owner: UUID): Int {
        dataSource.connection.use { connection ->
            connection.prepareStatement(sql).use { statement ->
                statement.setString(1, setId.toString())
                statement.setString(2, owner.toString())
                statement.executeQuery().use { result ->
                    return if (result.next()) result.getInt(1) else 0
                }
            }
        }
    }
}
