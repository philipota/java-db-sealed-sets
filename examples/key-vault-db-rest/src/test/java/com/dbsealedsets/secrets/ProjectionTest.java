package com.dbsealedsets.secrets;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.extension.ExtendWith;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

@ExtendWith(DbResetExtension.class)
@QuarkusTest
public class ProjectionTest {
    @Inject SecretSetService svc;

    @Test
    void listReturnsSummaryFieldsOnly() {
        UUID owner = UuidV7.generate();
        String token = TestJwtUtil.tokenFor(owner);
        given().header("Authorization", "Bearer " + token)
            .contentType("application/json").queryParam("name", "proj")
            .body("{\"secrets\":{\"k\":\"v\"}}")
            .when().post("/api/owners/" + owner + "/secret-sets").then().statusCode(200);
        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + owner + "/secret-sets")
            .then().statusCode(200)
            .body("items.size()", equalTo(1))
            .body("items[0].id", notNullValue())
            .body("items[0].name", equalTo("proj"))
            .body("items[0].keyVersion", notNullValue())
            .body("items[0].encryptedBlob", nullValue())
            .body("items[0].encrypted_blob", nullValue());
        try { svc.deleteAllSets(owner); } catch (Exception ignored) {}
    }

    @Test
    void serviceListSetSummariesReturnsProjection() {
        UUID owner = UuidV7.generate();
        try {
            svc.createSet(owner, "proj2", java.util.Map.of("k", "v"));
            java.util.List<com.dbsealedsets.keyvaultdb.SecretSetInfo> items = svc.listSetSummaries(owner, null, 0, 20, null);
            org.junit.jupiter.api.Assertions.assertEquals(1, items.size());
            org.junit.jupiter.api.Assertions.assertEquals("proj2", items.get(0).name());
            org.junit.jupiter.api.Assertions.assertTrue(items.get(0).keyVersion() > 0);
        } catch (Exception e) {
            throw new RuntimeException(e);
        } finally {
            try { svc.deleteAllSets(owner); } catch (Exception ignored) {}
        }
    }
}
