package com.dbsealedsets.keyvaultdb.it;

import com.dbsealedsets.keyvaultdb.KeyVaultDb;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.Map;
import java.util.UUID;

/** Minimal consumer application: it only injects and uses the public API. */
@ApplicationScoped
public class KeyVaultDbItApp {

    @Inject
    KeyVaultDb db;

    public Map<String, String> storeAndRead(UUID ownerId, String name, Map<String, String> secrets) {
        UUID setId = db.createSet(ownerId, name, secrets);
        return db.readSet(ownerId, setId);
    }
}
