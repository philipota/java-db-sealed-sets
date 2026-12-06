package com.dbsealedsets.secrets;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.extension.ExtendWith;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(DbResetExtension.class)
@QuarkusTest
@TestProfile(PqJwtTestProfile.class)
class PqJwtTest {

    @Test
    void issuedTokenHasMlDsaHeaderAndIsAccepted() {
        String admin = TestJwtUtil.adminToken(UUID.randomUUID());
        io.restassured.response.Response res = given().header("Authorization", "Bearer " + admin)
                .contentType("application/json")
                .post("/api/admin/owners")
                .then().statusCode(201)
                .extract().response();
        String token = res.jsonPath().getString("token");
        UUID ownerId = UUID.fromString(res.jsonPath().getString("ownerId"));

        assertEquals("ML-DSA-65", PqJwtSupport.headerField(token, "alg"));
        assertNotNull(PqJwtSupport.headerField(token, "typ"));

        given().header("Authorization", "Bearer " + token)
                .get("/api/owners/" + ownerId + "/secret-sets")
                .then().statusCode(200);
    }

    @Test
    void tokenWithoutMlDsaAlgIsRejected() {
        UUID owner = UUID.randomUUID();
        // Build a token whose header alg is not ML-DSA-65.
        String token = TestJwtUtil.tokenWithAlg(owner, "ES256");
        given().header("Authorization", "Bearer " + token)
                .get("/api/owners/" + owner + "/secret-sets")
                .then().statusCode(401);
    }

    @Test
    void tamperedPayloadIsRejected() {
        String admin = TestJwtUtil.adminToken(UUID.randomUUID());
        io.restassured.response.Response res = given().header("Authorization", "Bearer " + admin)
                .contentType("application/json")
                .post("/api/admin/owners")
                .then().statusCode(201)
                .extract().response();
        String token = res.jsonPath().getString("token");
        String ownerIdStr = res.jsonPath().getString("ownerId");

        String[] parts = token.split("\\.", -1);
        String payload = parts[1];
        char c = payload.charAt(0);
        char replacement = (c == 'A') ? 'B' : 'A';
        String tamperedPayload = replacement + payload.substring(1);
        String tampered = parts[0] + "." + tamperedPayload + "." + parts[2];

        given().header("Authorization", "Bearer " + tampered)
                .get("/api/owners/" + ownerIdStr + "/secret-sets")
                .then().statusCode(401);
    }

}
