package com.dbsealedsets.secrets;

import com.dbsealedsets.keyvaultdb.jpa.SecretSetEntity;
import com.google.crypto.tink.Aead;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.extension.ExtendWith;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** The configured current version (v2) is used on writes, not a hard-coded 1. */
@ExtendWith(DbResetExtension.class)
@QuarkusTest
public class TwoKeyRotationTest {
    @Inject SecretSetService svc;
    @Inject com.dbsealedsets.keyvaultdb.KeyProvider tink;
    @Inject EntityManager em;

    @Test
    void createSetUsesConfiguredCurrentVersion() throws Exception {
        assertEquals(2, tink.currentVersion());
        UUID owner = UuidV7.generate();
        com.dbsealedsets.keyvaultdb.SecretSetInfo row = svc.createSet(owner, "v2-set", Map.of("password", "secret"));
        assertEquals(2, row.keyVersion());
        assertEquals(2, readKeyVersion(row.id()));
        assertEquals("secret", svc.readSetById(owner, row.id()).get("password"));

        svc.updateEntry(owner, row.id(), "other", "value");
        assertEquals(2, readKeyVersion(row.id()));
        svc.updateSet(owner, row.id(), Map.of("password", "secret2"));
        assertEquals(2, readKeyVersion(row.id()));
        svc.deleteEntry(owner, row.id(), "other");
        assertEquals(2, readKeyVersion(row.id()));
        assertEquals("secret2", svc.readSetById(owner, row.id()).get("password"));
        svc.deleteSet(owner, row.id());
    }

    @Test
    void currentAndPreviousKeysAreDistinct() throws Exception {
        Aead current = tink.current();
        Aead previous = tink.keyFor(tink.currentVersion() - 1);
        assertNotNull(current);
        assertNotNull(previous);
        byte[] aad = "owner:id".getBytes(StandardCharsets.UTF_8);
        byte[] blob = current.encrypt("plain".getBytes(StandardCharsets.UTF_8), aad);
        assertArrayEquals("plain".getBytes(StandardCharsets.UTF_8), current.decrypt(blob, aad));
        assertThrows(Exception.class, () -> previous.decrypt(blob, aad));
    }

    private int readKeyVersion(UUID id) {
        return QuarkusTransaction.requiringNew().call(() -> {
            SecretSetEntity entity = em.find(SecretSetEntity.class, id);
            return entity == null ? -1 : entity.getKeyVersion();
        });
    }
}
