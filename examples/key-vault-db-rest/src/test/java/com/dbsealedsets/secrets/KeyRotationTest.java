package com.dbsealedsets.secrets;
import com.dbsealedsets.keyvaultdb.KeyProvider;
import com.dbsealedsets.keyvaultdb.SecretSetInfo;
import com.dbsealedsets.keyvaultdb.jpa.SecretSetEntity;
import com.google.crypto.tink.Aead;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.extension.ExtendWith;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
@ExtendWith(DbResetExtension.class)
@QuarkusTest
public class KeyRotationTest {
    @Inject SecretSetService svc;
    @Inject KeyRotationService rotation;
    @Inject KeyProvider tink;
    @Inject EntityManager em;
    @Test void statusCounts() throws Exception {
        UUID owner = UUID.randomUUID();
        String token = TestJwtUtil.tokenFor(owner);
        svc.createSet(owner, "s", java.util.Map.of("k","v"));
        given().header("Authorization","Bearer "+token)
            .when().get("/api/owners/" + owner + "/secret-sets/rotation/status")
            .then().statusCode(200)
            .body("currentVersion", equalTo(2))
            .body("total", equalTo(1))
            .body("upToDate", equalTo(1))
            .body("needsRotation", equalTo(0));
        svc.deleteAllSets(owner);
    }
    @Test void idempotentRotation() throws Exception {
        UUID owner = UUID.randomUUID();
        String token = TestJwtUtil.tokenFor(owner);
        svc.createSet(owner, "s", java.util.Map.of("k","v"));
        given().header("Authorization","Bearer "+token)
            .when().post("/api/owners/" + owner + "/secret-sets/rotation")
            .then().statusCode(200)
            .body("rotated", equalTo(0))
            .body("skipped", equalTo(1));
        svc.deleteAllSets(owner);
    }

    /** Only stale sets rotate, and re-running the sweep rotates nothing. */
    @Test void rotatesOnlyStaleSetsAndThenIsIdempotent() throws Exception {
        UUID owner = UUID.randomUUID();
        SecretSetInfo stale = svc.createSet(owner, "stale", Map.of("k", "from-old-key"));
        svc.createSet(owner, "current", Map.of("k", "on-current-key"));
        makeStale(stale.id(), owner);

        KeyRotationService.RotationResult first = rotation.rotateOwnerSets(owner);
        assertEquals(1, first.rotated());
        assertEquals(1, first.skipped());
        assertEquals(0, first.failed());
        assertTrue(first.failedIds().isEmpty());
        assertEquals(tink.currentVersion(), readKeyVersion(stale.id()));
        assertEquals("from-old-key", svc.readSetById(owner, stale.id()).get("k"));

        KeyRotationService.RotationResult second = rotation.rotateOwnerSets(owner);
        assertEquals(0, second.rotated());
        assertEquals(2, second.skipped());
        assertEquals(0, second.failed());

        svc.deleteAllSets(owner);
    }

    /** Re-encrypts a freshly created row with the previous key and tags it with that version. */
    private void makeStale(UUID id, UUID owner) {
        int previousVersion = tink.currentVersion() - 1;
        Aead current = tink.current();
        Aead previous = tink.keyFor(previousVersion);
        assertNotNull(previous, "the previous key must be available");
        QuarkusTransaction.requiringNew().run(() -> {
            try {
                SecretSetEntity entity = em.find(SecretSetEntity.class, id);
                byte[] aad = aad(owner, id, entity.getName(), entity.getKeyVersion());
                byte[] plain = current.decrypt(Base64.getDecoder().decode(entity.getEncryptedBlob()), aad);
                byte[] previousAad = aad(owner, id, entity.getName(), previousVersion);
                entity.setEncryptedBlob(Base64.getEncoder().encodeToString(previous.encrypt(plain, previousAad)));
                entity.setKeyVersion(previousVersion);
                entity.setKeyFingerprint(tink.fingerprint(previousVersion).orElse(null));
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private static byte[] aad(UUID owner, UUID id, String name, int keyVersion) {
        try {
            Class<?> c = Class.forName("com.dbsealedsets.keyvaultdb.jpa.SecretCodec");
            java.lang.reflect.Method m = c.getDeclaredMethod(
                    "aad", UUID.class, UUID.class, String.class, int.class);
            m.setAccessible(true);
            return (byte[]) m.invoke(null, owner, id, name, keyVersion);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private int readKeyVersion(UUID id) {
        return QuarkusTransaction.requiringNew().call(() -> {
            SecretSetEntity entity = em.find(SecretSetEntity.class, id);
            return entity == null ? -1 : entity.getKeyVersion();
        });
    }
}
