package com.dbsealedsets.secrets;

import com.dbsealedsets.keyvaultdb.jpa.SecretSetEntity;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.extension.ExtendWith;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import java.util.Map;
import java.util.UUID;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

@ExtendWith(DbResetExtension.class)
@QuarkusTest
public class RotationAggregateTest {
    @Inject SecretSetService svc;
    @Inject KeyRotationService rotation;
    @Inject EntityManager em;

    void persistOldVersion(UUID owner) {
        QuarkusTransaction.requiringNew().run(() -> {
            SecretSetEntity entity = new SecretSetEntity();
            entity.setId(UuidV7.generate());
            entity.setOwnerId(owner);
            entity.setName("old");
            entity.setKeyVersion(1);
            entity.setEncryptedBlob("AAAA");
            entity.setVersion(0);
            em.persist(entity);
        });
    }

    @Test
    void adminStatusAggregatesAcrossOwners() throws Exception {
        UUID ownerA = UUID.randomUUID();
        UUID ownerB = UUID.randomUUID();
        KeyRotationService.RotationStatus before = rotation.aggregateStatus();

        svc.createSet(ownerA, "new", Map.of("k", "v"));
        persistOldVersion(ownerB);

        String admin = TestJwtUtil.adminToken(ownerA);
        given().header("Authorization", "Bearer " + admin)
            .when().get("/api/admin/rotation")
            .then().statusCode(200)
            .body("currentVersion", equalTo(2))
            .body("total", equalTo((int) (before.total() + 2)))
            .body("upToDate", equalTo((int) (before.upToDate() + 1)))
            .body("needsRotation", equalTo((int) (before.needsRotation() + 1)));

        svc.deleteAllSets(ownerA);
        svc.deleteAllSets(ownerB);
    }

    @Test
    void adminStatusReturnsOk() {
        String admin = TestJwtUtil.adminToken(UUID.randomUUID());
        given().header("Authorization", "Bearer " + admin)
            .when().get("/api/admin/rotation")
            .then().statusCode(200);
    }
}
