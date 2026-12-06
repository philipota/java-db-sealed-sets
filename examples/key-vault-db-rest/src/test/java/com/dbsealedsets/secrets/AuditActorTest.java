package com.dbsealedsets.secrets;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.crypto.tink.Aead;
import com.dbsealedsets.keyvaultdb.jpa.SecretSetEntity;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import com.dbsealedsets.keyvaultdb.KeyProvider;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

@QuarkusTest
public class AuditActorTest {
    private static final UUID OWNER = UUID.fromString("33333333-4444-5555-6666-777777777777");
    private static final UUID ADMIN = UUID.fromString("99999999-8888-7777-6666-555555555555");
    private static final String BASE = "/api/owners/" + OWNER + "/secret-sets";

    @Inject SecretSetService svc;
    @Inject KeyProvider tink;
    @Inject EntityManager em;
    @Inject ObjectMapper mapper;

    @BeforeEach
    void cleanup() {
        try { svc.deleteAllSets(OWNER); } catch (Exception ignored) {}
    }

    private String adminToken() { return TestJwtUtil.adminToken(ADMIN); }

    private void persistOldVersionSet(UUID owner, UUID id) throws Exception {
        Aead previous = tink.keyFor(1);
        byte[] aad = aad(owner, id, "legacy-v1", 1);
        byte[] blob = previous.encrypt(encode(Map.of("k", "v")), aad);
        String enc = Base64.getEncoder().encodeToString(blob);
        QuarkusTransaction.requiringNew().run(() -> {
            SecretSetEntity entity = new SecretSetEntity();
            entity.setId(id);
            entity.setOwnerId(owner);
            entity.setName("legacy-v1");
            entity.setKeyVersion(1);
            entity.setEncryptedBlob(enc);
            entity.setVersion(0);
            em.persist(entity);
        });
    }

    @Test
    void adminActingOnOwnerRecordsActorAndTarget() {
        given().contentType("application/json")
            .header("Authorization", "Bearer " + adminToken())
            .body("{\"secrets\":{\"user\":\"svc_a\",\"password\":\"passA\"}}")
            .when().post(BASE)
            .then().statusCode(200);

        given().header("Authorization", "Bearer " + adminToken())
            .queryParam("owner", OWNER)
            .queryParam("action", "CREATE_SET")
            .when().get("/api/admin/audit")
            .then().statusCode(200)
            .body("items.size()", greaterThan(0))
            .body("items[0].action", equalTo("CREATE_SET"))
            .body("items[0].actorOwnerId", equalTo(ADMIN.toString()))
            .body("items[0].targetOwnerId", equalTo(OWNER.toString()));
    }

    @Test
    void adminOwnerAuditIncludesAdminEventsWhileOwnerAuditDoesNot() {
        UUID owner = UuidV7.generate();
        String base = "/api/owners/" + owner + "/secret-sets";

        // Admin acts on the owner: actor = ADMIN, target = owner.
        given().contentType("application/json")
            .header("Authorization", "Bearer " + adminToken())
            .body("{\"secrets\":{\"k\":\"admin\"}}")
            .when().post(base)
            .then().statusCode(200);

        // The owner acts on itself: actor = owner, target = owner.
        given().contentType("application/json")
            .header("Authorization", "Bearer " + TestJwtUtil.tokenFor(owner))
            .body("{\"secrets\":{\"k\":\"owner\"}}")
            .when().post(base)
            .then().statusCode(200);

        // Admin owner view: every event targeting the owner, including admin actions.
        given().header("Authorization", "Bearer " + adminToken())
            .queryParam("size", 100)
            .when().get("/api/owners/" + owner + "/audit")
            .then().statusCode(200)
            .body("items.size()", equalTo(2))
            .body("items.actorOwnerId", hasItems(ADMIN.toString(), owner.toString()));

        // Normal owner view: only its own actions on its own resources.
        given().header("Authorization", "Bearer " + TestJwtUtil.tokenFor(owner))
            .queryParam("size", 100)
            .when().get("/api/owners/" + owner + "/audit")
            .then().statusCode(200)
            .body("items.size()", equalTo(1))
            .body("items[0].actorOwnerId", equalTo(owner.toString()))
            .body("items[0].targetOwnerId", equalTo(owner.toString()));

        svc.deleteAllSets(owner);
    }

    @Test
    void rotationAuditsRecordTheRealAdminActor() throws Exception {
        UUID owner = UuidV7.generate();
        UUID setId = UuidV7.generate();
        persistOldVersionSet(owner, setId);

        // Admin rotates one owner: ROTATE_SET is written in the rotation transaction.
        given().header("Authorization", "Bearer " + adminToken())
            .when().post("/api/owners/" + owner + "/secret-sets/rotation")
            .then().statusCode(200)
            .body("rotated", equalTo(1));

        given().header("Authorization", "Bearer " + adminToken())
            .queryParam("owner", owner)
            .queryParam("action", "ROTATE_SET")
            .when().get("/api/admin/audit")
            .then().statusCode(200)
            .body("items.size()", greaterThan(0))
            .body("items[0].action", equalTo("ROTATE_SET"))
            .body("items[0].actorOwnerId", equalTo(ADMIN.toString()))
            .body("items[0].targetOwnerId", equalTo(owner.toString()));

        // Admin rotates everything: ROTATE_ALL has no target owner but keeps the real actor.
        given().header("Authorization", "Bearer " + adminToken())
            .contentType("application/json")
            .when().post("/api/admin/rotation")
            .then().statusCode(200);

        given().header("Authorization", "Bearer " + adminToken())
            .queryParam("action", "ROTATE_ALL")
            .when().get("/api/admin/audit")
            .then().statusCode(200)
            .body("items.size()", greaterThan(0))
            .body("items[0].action", equalTo("ROTATE_ALL"))
            .body("items[0].actorOwnerId", equalTo(ADMIN.toString()));

        svc.deleteSet(owner, setId);
    }

    private static byte[] aad(UUID owner, UUID id, String name, int keyVersion) {
        try {
            Class<?> c = Class.forName("com.dbsealedsets.keyvaultdb.jpa.SecretCodec");
            java.lang.reflect.Method m = c.getDeclaredMethod(
                    "aad", UUID.class, UUID.class, String.class, int.class);
            m.setAccessible(true);
            return (byte[]) m.invoke(null, owner, id, name, keyVersion);
        } catch (Exception e) { throw new RuntimeException(e); }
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
