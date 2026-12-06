package com.dbsealedsets.secrets;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.extension.ExtendWith;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

@ExtendWith(DbResetExtension.class)
@QuarkusTest
@TestProfile(RateLimitTestProfile.class)
public class RateLimitTest {

    private UUID admin;
    private UUID other;

    @BeforeEach
    void freshIds() {
        admin = UuidV7.generate();
        other = UuidV7.generate();
    }

    @Test
    void firstTwoRequestsSucceedThirdIsRateLimited() {
        String token = TestJwtUtil.adminToken(admin);
        given().header("Authorization", "Bearer " + token)
                .when().get("/api/admin/audit")
                .then().statusCode(200);
        given().header("Authorization", "Bearer " + token)
                .when().get("/api/admin/audit")
                .then().statusCode(200);
        given().header("Authorization", "Bearer " + token)
                .when().get("/api/admin/audit")
                .then().statusCode(429)
                .header("Retry-After", notNullValue())
                .body("error", equalTo("rate_limited"));
    }

    @Test
    void differentSubjectIsNotLimited() {
        String token = TestJwtUtil.adminToken(other);
        given().header("Authorization", "Bearer " + token)
                .when().get("/api/admin/audit")
                .then().statusCode(200);
    }

    @Test
    void healthEndpointIsNotLimited() {
        for (int i = 0; i < 5; i++) {
            given().when().get("/q/health")
                    .then().statusCode(200);
        }
    }
}
