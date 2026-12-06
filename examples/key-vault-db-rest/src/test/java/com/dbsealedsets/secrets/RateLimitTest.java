package com.dbsealedsets.secrets;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

@QuarkusTest
@TestProfile(RateLimitTestProfile.class)
public class RateLimitTest {

    private static final UUID ADMIN = UuidV7.generate();
    private static final UUID OTHER = UuidV7.generate();

    @Test
    void firstTwoRequestsSucceedThirdIsRateLimited() {
        String token = TestJwtUtil.adminToken(ADMIN);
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
        String token = TestJwtUtil.adminToken(OTHER);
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
