package com.dbsealedsets.secrets;

import com.dbsealedsets.keyvaultdb.jpa.SecretSetEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.crypto.tink.Aead;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.extension.ExtendWith;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;

import java.util.Base64;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Reads a set encrypted with v(n-1), rotates it, then reads it back with v(n). */
@ExtendWith(DbResetExtension.class)
@QuarkusTest
public class CryptoRotationTest {
    @Inject com.dbsealedsets.keyvaultdb.KeyProvider tink;
    @Inject EntityManager em;
    @Inject com.dbsealedsets.keyvaultdb.KeyVaultDb db;
    @Inject SecretSetService svc;
    @Inject KeyRotationService rotation;
    @Inject ObjectMapper mapper;

    private static byte[] aad(UUID owner, UUID id, String name, int keyVersion) {
        try {
            Class<?> c = Class.forName("com.dbsealedsets.keyvaultdb.jpa.SecretCodec");
            java.lang.reflect.Method m = c.getDeclaredMethod(
                    "aad", UUID.class, UUID.class, String.class, int.class);
            m.setAccessible(true);
            return (byte[]) m.invoke(null, owner, id, name, keyVersion);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    @Test
    void previousThenRotateThenCurrent() throws Exception {
        int current = tink.currentVersion();
        int previous = current - 1;
        UUID owner = UuidV7.generate();
        UUID id = UuidV7.generate();

        Aead previousKey = tink.keyFor(previous);
        Aead currentKey = tink.current();
        assertNotNull(previousKey, "the previous key must be available");
        assertNotNull(currentKey);

        byte[] previousAad = aad(owner, id, "old-version", previous);
        byte[] blob = previousKey.encrypt(encode(Map.of("k", "v1")), previousAad);
        // The two versions must be distinct keys: v(n) cannot decrypt a v(n-1) blob.
        assertThrows(Exception.class, () -> currentKey.decrypt(blob, previousAad));

        QuarkusTransaction.requiringNew().run(() -> insertRow(id, owner, "old-version", previous, Base64.getEncoder().encodeToString(blob)));

        assertEquals("v1", svc.readSetById(owner, id).get("k"));

        KeyRotationService.RotationResult result = rotation.rotateOwnerSets(owner);
        assertEquals(1, result.rotated());
        assertEquals(0, result.failed());
        // The row was read earlier in this test method; a fresh transaction sees the update.
        assertEquals(current, readKeyVersion(id));

        assertEquals("v1", svc.readSetById(owner, id).get("k"));
        byte[] rotatedBlob = Base64.getDecoder().decode(readBlob(id));
        byte[] rotatedAad = aad(owner, id, "old-version", current);
        assertThrows(Exception.class, () -> previousKey.decrypt(rotatedBlob, rotatedAad));
        assertArrayEquals(encode(Map.of("k", "v1")),
                currentKey.decrypt(rotatedBlob, rotatedAad));

        svc.deleteSet(owner, id);
    }

    private void insertRow(UUID id, UUID owner, String name, int kv, String blob) {
        SecretSetEntity entity = new SecretSetEntity();
        entity.setId(id);
        entity.setOwnerId(owner);
        entity.setName(name);
        entity.setKeyVersion(kv);
        entity.setEncryptedBlob(blob);
        entity.setVersion(0);
        em.persist(entity);
    }
    private String readBlob(UUID id) {
        return QuarkusTransaction.requiringNew().call(() ->
                em.find(SecretSetEntity.class, id).getEncryptedBlob());
    }
    private int readKeyVersion(UUID id) {
        return QuarkusTransaction.requiringNew().call(() ->
                em.find(SecretSetEntity.class, id).getKeyVersion());
    }

    private static byte[] encode(Map<String, String> secrets) {
        try {
            Class<?> c = Class.forName("com.dbsealedsets.keyvaultdb.jpa.SecretCodec");
            java.lang.reflect.Method m = c.getDeclaredMethod("encode", Map.class);
            m.setAccessible(true);
            return (byte[]) m.invoke(null, secrets);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

}
