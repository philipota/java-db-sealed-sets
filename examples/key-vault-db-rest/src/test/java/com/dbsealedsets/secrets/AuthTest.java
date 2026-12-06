package com.dbsealedsets.secrets;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;
@ExtendWith(DbResetExtension.class)
@QuarkusTest
public class AuthTest {
    @Test void noToken401() {
        UUID owner = UUID.randomUUID();
        given().when().get("/api/owners/" + owner + "/secret-sets")
            .then().statusCode(401);
    }
    @Test void crossOwner403() {
        UUID ownerA = UUID.randomUUID();
        UUID ownerB = UUID.randomUUID();
        String tokenA = TestJwtUtil.tokenFor(ownerA);
        given().header("Authorization", "Bearer " + tokenA)
            .when().get("/api/owners/" + ownerB + "/secret-sets")
            .then().statusCode(403);
    }
    @Test void validOwner200() {
        UUID owner = UUID.randomUUID();
        String token = TestJwtUtil.tokenFor(owner);
        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + owner + "/secret-sets")
            .then().statusCode(200);
    }
    @Test void adminAccess() {
        UUID owner = UUID.randomUUID();
        String admin = TestJwtUtil.adminToken(owner);
        given().header("Authorization", "Bearer " + admin)
            .when().get("/api/admin/audit")
            .then().statusCode(200);
        UUID other = UUID.randomUUID();
        String user = TestJwtUtil.tokenFor(other);
        given().header("Authorization", "Bearer " + user)
            .when().get("/api/admin/audit")
            .then().statusCode(403);
    }
}