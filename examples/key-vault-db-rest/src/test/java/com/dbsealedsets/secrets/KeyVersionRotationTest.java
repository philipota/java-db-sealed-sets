package com.dbsealedsets.secrets;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.crypto.tink.Aead;
import com.dbsealedsets.keyvaultdb.jpa.SecretSetEntity;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.extension.ExtendWith;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.junit.QuarkusTestProfile;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import com.dbsealedsets.keyvaultdb.SecretSetInfo;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Rotation with two genuinely distinct keys supplied by a dedicated profile:
 *  the v1 file and the v2 file are written before the Quarkus test application starts. */
@ExtendWith(DbResetExtension.class)
@QuarkusTest
@TestProfile(KeyVersionRotationTest.TwoDistinctKeysProfile.class)
public class KeyVersionRotationTest {

    public static class TwoDistinctKeysProfile implements QuarkusTestProfile {
        static final Path DIR = Path.of("target/test-keys");
        static final Path CURRENT = DIR.resolve("current-v2.bin");
        static final Path PREVIOUS = DIR.resolve("previous-v1.bin");

        static {
            try {
                Files.createDirectories(DIR);
                byte[] v2 = new byte[32];
                byte[] v1 = new byte[32];
                Arrays.fill(v2, (byte) 0x22);
                Arrays.fill(v1, (byte) 0x11);
                Files.write(CURRENT, v2);
                Files.write(PREVIOUS, v1);
            } catch (IOException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "secrets.master-key.current-path", CURRENT.toString(),
                    "secrets.master-key.previous-path", PREVIOUS.toString(),
                    "secrets.master-key.current-version", "2",
                    "quarkus.key-vault-db.master-key-path", CURRENT.toString(),
                    "quarkus.key-vault-db.previous-key-path", PREVIOUS.toString(),
                    "quarkus.key-vault-db.current-version", "2");
        }
    }

    @Inject com.dbsealedsets.keyvaultdb.KeyProvider tink;
    @Inject KeyRotationService rotation;
    @Inject SecretSetService svc;
    @Inject EntityManager em;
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

    /** A newly created row is tagged with the configured current version and is
     *  decryptable with the Aead returned by keyFor(that version). */
    @Test
    void createdSetIsDecryptableWithCurrentKeyFor() throws Exception {
        assertEquals(2, rotation.getCurrentVersion());
        UUID owner = UuidV7.generate();
        SecretSetInfo row = svc.createSet(owner, "current", Map.of("password", "p1"));
        try {
            assertEquals(2, row.keyVersion());
            Aead current = tink.keyFor(row.keyVersion());
            assertNotNull(current);
            String blob = readBlob(row.id());
            byte[] plain = current.decrypt(Base64.getDecoder().decode(blob),
                    aad(owner, row.id(), row.name(), row.keyVersion()));
            assertEquals("p1", decode(plain).get("password"));
            assertEquals("p1", svc.readSetById(owner, row.id()).get("password"));
        } finally {
            svc.deleteSet(owner, row.id());
        }
    }

    /** v1 blob -> read through previousAead -> rotate to v2 -> read with current only. */
    @Test
    void v1BlobRotatesToV2AndIsThenReadableWithCurrentKeyOnly() throws Exception {
        Aead previous = tink.keyFor(1);
        Aead current = tink.keyFor(2);
        assertNotNull(previous, "v1 key must resolve to previousAead");
        assertNotNull(current, "v2 key must resolve to currentAead");

        UUID owner = UuidV7.generate();
        UUID id = UuidV7.generate();
        String name = "legacy-v1";
        byte[] v1Aad = aad(owner, id, name, 1);
        byte[] v1Blob = previous.encrypt(encode(Map.of("k", "from-v1")), v1Aad);
        // Distinct keys: the current key cannot read a v1 blob.
        assertThrows(Exception.class, () -> current.decrypt(v1Blob, v1Aad));

        QuarkusTransaction.requiringNew().run(() -> insertRow(id, owner, name, 1, Base64.getEncoder().encodeToString(v1Blob)));

        // Read while still tagged v1: keyFor(1) resolves to the previous key.
        assertEquals("from-v1", svc.readSetById(owner, id).get("k"));

        var result = rotation.rotateOwnerSets(owner);
        assertEquals(1, result.rotated());
        assertEquals(0, result.failed());
        // A fresh transaction sees the rotation update.
        assertEquals(2, readKeyVersion(id));

        // After rotation the blob is readable with current only.
        byte[] rotatedBlob = Base64.getDecoder().decode(readBlob(id));
        byte[] rotatedAad = aad(owner, id, name, 2);
        assertEquals("from-v1", decode(current.decrypt(rotatedBlob, rotatedAad)).get("k"));
        assertThrows(Exception.class, () -> previous.decrypt(rotatedBlob, rotatedAad));
        assertEquals("from-v1", svc.readSetById(owner, id).get("k"));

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
    @SuppressWarnings("unchecked")
    private static Map<String, Object> decode(byte[] plain) {
        try {
            Class<?> c = Class.forName("com.dbsealedsets.keyvaultdb.jpa.SecretCodec");
            java.lang.reflect.Method m = c.getDeclaredMethod("decode", byte[].class);
            m.setAccessible(true);
            return (Map<String, Object>) m.invoke(null, plain);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

}
