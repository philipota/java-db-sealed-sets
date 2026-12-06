package com.dbsealedsets.keyvaultdb.it

import com.dbsealedsets.keyvaultdb.KeyVaultDb
import jakarta.enterprise.context.ApplicationScoped
import jakarta.inject.Inject
import java.util.UUID

/** Minimal consumer application: it only injects and uses the public Java API. */
@ApplicationScoped
class KeyVaultDbItApp {

    @Inject
    lateinit var db: KeyVaultDb

    fun storeAndRead(ownerId: UUID, name: String, secrets: Map<String, String>): Map<String, String> {
        val setId = db.createSet(ownerId, name, secrets)
        return db.readSet(ownerId, setId)
    }
}
