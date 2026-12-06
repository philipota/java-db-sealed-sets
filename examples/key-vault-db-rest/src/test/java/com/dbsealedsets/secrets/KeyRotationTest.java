package com.dbsealedsets.secrets;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;
@QuarkusTest
public class KeyRotationTest {
    @Inject SecretSetService svc;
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
}
