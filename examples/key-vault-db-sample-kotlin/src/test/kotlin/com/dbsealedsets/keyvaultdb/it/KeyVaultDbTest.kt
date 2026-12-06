package com.dbsealedsets.keyvaultdb.it

import com.dbsealedsets.keyvaultdb.KeyVaultDb
import com.dbsealedsets.keyvaultdb.KeyVaultDbException
import com.dbsealedsets.keyvaultdb.KeyVaultLimits
import com.dbsealedsets.keyvaultdb.SecretSetInfo
import com.dbsealedsets.keyvaultdb.UuidV7
import io.agroal.api.AgroalDataSource
import io.quarkus.test.junit.QuarkusTest
import jakarta.inject.Inject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.sql.Connection
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

@QuarkusTest
class KeyVaultDbTest {

    @Inject
    lateinit var db: KeyVaultDb

    @Inject
    lateinit var app: KeyVaultDbItApp

    @Inject
    lateinit var dataSource: AgroalDataSource

    private val createdOwners = mutableListOf<UUID>()

    /** A fresh owner per test method; its rows are removed in [deleteCreatedSets]. */
    private fun newOwner(): UUID {
        val owner = UuidV7.generate()
        createdOwners.add(owner)
        return owner
    }

    @AfterEach
    fun deleteCreatedSets() {
        for (owner in createdOwners) {
            runCatching {
                for (info in listAll(owner)) db.deleteSet(owner, info.id())
            }
        }
    }

    @Test
    fun createsConfiguredTableWithPortableColumnTypes() {
        assertTrue(tableExists("kv_secret_sets"),
            "the default table prefix must create kv_secret_sets")
        assertFalse(tableExists("secret_sets"),
            "the library must no longer create an unprefixed legacy table")

        val columns = columnTypes("kv_secret_sets")
        val idType = columns["id"]
        val ownerType = columns["owner_id"]
        assertNotNull(idType, "id column must exist")
        assertNotNull(ownerType, "owner_id column must exist")
        assertTrue(idType!!.lowercase(Locale.ROOT).contains("char"),
            "id must be stored as text, got $idType")
        assertTrue(ownerType!!.lowercase(Locale.ROOT).contains("char"),
            "owner_id must be stored as text, got $ownerType")
        assertNotNull(columns["encrypted_blob"])
        assertNotNull(columns["key_version"])
        assertNotNull(columns["version"])
    }

    @Test
    fun createsAndReadsEncryptedSet() {
        val owner = newOwner()
        val secrets = mapOf("user" to "alice", "password" to "s3cr3t")

        val setId = db.createSet(owner, "db-password", secrets)

        assertEquals(7, setId.version(), "set ids must be UUIDv7")
        assertEquals(secrets, db.readSet(owner, setId))
        val info: List<SecretSetInfo> = listAll(owner)
        assertEquals(1, info.size)
        assertEquals(setId, info[0].id())
        assertEquals("db-password", info[0].name())
        assertEquals(1, info[0].keyVersion())
        assertNotNull(info[0].createdAt())
        assertNotNull(info[0].updatedAt())
    }

    @Test
    fun anotherOwnerCannotReadOrModify() {
        val owner = newOwner()
        val other = UuidV7.generate()
        val setId = db.createSet(owner, "owner-only", mapOf("key" to "value"))

        assertThrows(KeyVaultDbException::class.java) { db.readSet(other, setId) }
        assertThrows(KeyVaultDbException::class.java) { db.updateSet(other, setId, mapOf("key" to "stolen")) }
        assertThrows(KeyVaultDbException::class.java) { db.updateEntry(other, setId, "key", "stolen") }
        assertThrows(KeyVaultDbException::class.java) { db.deleteSet(other, setId) }
        assertTrue(listAll(other).isEmpty())
        assertEquals(mapOf("key" to "value"), db.readSet(owner, setId))
    }

    @Test
    fun updatesEntriesAndWholeSet() {
        val owner = newOwner()
        val setId = db.createSet(owner, "mutable", mapOf("a" to "1", "b" to "2"))

        db.updateEntry(owner, setId, "a", "3")
        db.updateEntry(owner, setId, "c", "4")
        assertEquals(mapOf("a" to "3", "b" to "2", "c" to "4"), db.readSet(owner, setId))

        db.deleteEntry(owner, setId, "b")
        db.deleteEntry(owner, setId, "missing")
        assertEquals(mapOf("a" to "3", "c" to "4"), db.readSet(owner, setId))

        db.updateSet(owner, setId, mapOf("only" to "one"))
        assertEquals(mapOf("only" to "one"), db.readSet(owner, setId))
        assertFalse(db.readSet(owner, setId).containsKey("a"))
    }

    @Test
    fun concurrentEntryUpdatesDoNotLoseChanges() {
        val owner = newOwner()
        val setId = db.createSet(owner, "concurrent", mapOf("base" to "0"))

        val workers = 5
        val pool = Executors.newFixedThreadPool(workers)
        val ready = CountDownLatch(workers)
        val start = CountDownLatch(1)
        val futures = ArrayList<Future<*>>()
        try {
            for (i in 0 until workers) {
                val index = i
                futures.add(pool.submit<Any?> {
                    ready.countDown()
                    start.await()
                    db.updateEntry(owner, setId, "k$index", "v$index")
                    null
                })
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS), "workers did not start")
            start.countDown()
            for (future in futures) {
                future.get(30, TimeUnit.SECONDS)
            }
        } finally {
            pool.shutdownNow()
        }

        val expected = linkedMapOf<String, String>()
        expected["base"] = "0"
        for (i in 0 until workers) {
            expected["k$i"] = "v$i"
        }
        assertEquals(expected, db.readSet(owner, setId),
            "each concurrent entry update must survive (no lost update)")
    }

    @Test
    fun deletesSet() {
        val owner = newOwner()
        val setId = db.createSet(owner, "temporary", mapOf("k" to "v"))

        db.deleteSet(owner, setId)

        assertThrows(KeyVaultDbException::class.java) { db.readSet(owner, setId) }
        assertTrue(listAll(owner).isEmpty())
    }

    @Test
    fun applicationCodeCanInjectTheApi() {
        val owner = newOwner()
        assertEquals(mapOf("token" to "abc"), app.storeAndRead(owner, "from-app", mapOf("token" to "abc")))
    }

    /** Pages through the bounded listing API until a short page. */
    private fun listAll(owner: UUID): List<SecretSetInfo> {
        val out = mutableListOf<SecretSetInfo>()
        var offset = 0
        while (true) {
            val page = db.listSets(owner, offset, KeyVaultLimits.MAX_PAGE_SIZE)
            out.addAll(page)
            if (page.size < KeyVaultLimits.MAX_PAGE_SIZE) return out
            offset += page.size
        }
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

    private fun columnTypes(table: String): Map<String, String> {
        val sql = "SELECT column_name, data_type FROM information_schema.columns WHERE LOWER(table_name) = LOWER(?)"
        val types = linkedMapOf<String, String>()
        dataSource.connection.use { connection ->
            connection.prepareStatement(sql).use { statement ->
                statement.setString(1, table)
                statement.executeQuery().use { result ->
                    while (result.next()) {
                        types[result.getString(1).lowercase(Locale.ROOT)] = result.getString(2)
                    }
                }
            }
        }
        return types
    }
}
