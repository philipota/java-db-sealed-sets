package com.dbsealedsets.secrets;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThan;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
public class TokenRevocationTest {
    private static final UUID ADMIN = UUID.fromString("99999999-8888-7777-6666-555555555555");
    private static final UUID USER = UUID.fromString("44444444-5555-6666-7777-888888888888");
    private static final String BASE = "/api/admin/owners";

    @Inject OwnerRepository owners;

    @BeforeEach
    @AfterEach
    @Transactional
    void resetOwners() {
        owners.deleteAll();
    }

    private static String adminToken() {
        return TestJwtUtil.adminToken(ADMIN);
    }

    private static Response createOwnerResponse() {
        return given().header("Authorization", "Bearer " + adminToken())
                .contentType("application/json")
                .when().post(BASE)
                .then().statusCode(201)
                .extract().response();
    }

    private static String issueToken(String ownerId) {
        return given().header("Authorization", "Bearer " + adminToken())
                .contentType("application/json")
                .when().post(BASE + "/" + ownerId + "/token")
                .then().statusCode(201)
                .extract().path("token");
    }

    private static String rotateToken(String ownerId) {
        return given().header("Authorization", "Bearer " + adminToken())
                .contentType("application/json")
                .when().post(BASE + "/" + ownerId + "/token/rotate")
                .then().statusCode(201)
                .extract().path("token");
    }

    private static JsonNode payload(String token) {
        try {
            String encoded = token.split("\\.")[1];
            return new ObjectMapper().readTree(Base64.getUrlDecoder().decode(encoded));
        } catch (Exception e) {
            throw new AssertionError("unable to decode JWT payload", e);
        }
    }

    private static int tokenVersion(String token) {
        JsonNode json = payload(token);
        assertTrue(json.has("tv"), "owner tokens must carry a tv claim");
        return json.get("tv").asInt();
    }

    @Test
    void tokensCarryVersionAndUniqueJtiAndRotationIncrementsVersion() {
        Response created = createOwnerResponse();
        String ownerId = created.path("ownerId");
        String createdToken = created.path("token");

        JsonNode createdClaims = payload(createdToken);
        assertEquals(1, createdClaims.get("tv").asInt(), "a new owner starts at token version 1");
        assertTrue(createdClaims.hasNonNull("jti"), "tokens must carry a jti");
        assertFalse(createdClaims.get("jti").asText().isBlank());

        String reissued = issueToken(ownerId);
        assertEquals(1, tokenVersion(reissued), "re-issuing must not bump the version");
        assertNotEquals(createdClaims.get("jti").asText(), payload(reissued).get("jti").asText(),
                "each token must have a distinct jti");

        String rotated = rotateToken(ownerId);
        assertEquals(2, tokenVersion(rotated), "rotation must increment the token version");
        assertNotEquals(payload(reissued).get("jti").asText(), payload(rotated).get("jti").asText());
    }

    @Test
    void rotationRevokesPreviousTokenAndNewTokenStillAuthenticates() {
        Response created = createOwnerResponse();
        String ownerId = created.path("ownerId");
        String oldToken = created.path("token");
        String ownerPath = "/api/owners/" + ownerId + "/secret-sets";

        given().header("Authorization", "Bearer " + oldToken)
                .when().get(ownerPath)
                .then().statusCode(200);

        String newToken = rotateToken(ownerId);
        assertEquals(2, tokenVersion(newToken));

        given().header("Authorization", "Bearer " + oldToken)
                .when().get(ownerPath)
                .then().statusCode(401)
                .header("WWW-Authenticate", equalTo("Bearer"))
                .body("error", equalTo("unauthorized"))
                .body("message", equalTo("Authentication required"));

        given().header("Authorization", "Bearer " + newToken)
                .when().get(ownerPath)
                .then().statusCode(200);

        given().header("Authorization", "Bearer " + adminToken())
                .queryParam("owner", ownerId)
                .queryParam("action", "AUTH_FAILED")
                .when().get("/api/admin/audit")
                .then().statusCode(200)
                .body("items.size()", greaterThan(0))
                .body("items[0].detail", equalTo("token_revoked"))
                .body("items[0].targetOwnerId", equalTo(ownerId));
    }

    @Test
    void adminTokenIsNotAffectedByOwnerTokenVersion() {
        // This admin subject has no owner row and the token carries a bogus version:
        // admin tokens must bypass the owner token-version check entirely.
        String adminWithVersion = TestJwtUtil.token(ADMIN, java.util.List.of("admin"),
                java.time.Instant.now(), java.time.Instant.now().plusSeconds(600),
                99, java.util.UUID.randomUUID().toString());

        given().header("Authorization", "Bearer " + adminWithVersion)
                .when().get("/api/admin/audit")
                .then().statusCode(200);
    }

    @Test
    void rotatingMissingOwnerReturnsNotFound() {
        given().header("Authorization", "Bearer " + adminToken())
                .contentType("application/json")
                .when().post(BASE + "/" + UUID.randomUUID() + "/token/rotate")
                .then().statusCode(404);
    }

    @Test
    void nonAdminCannotRotateToken() {
        String ownerId = createOwnerResponse().path("ownerId");
        String ownerToken = issueToken(ownerId);

        given().header("Authorization", "Bearer " + ownerToken)
                .contentType("application/json")
                .when().post(BASE + "/" + ownerId + "/token/rotate")
                .then().statusCode(403);

        given().header("Authorization", "Bearer " + TestJwtUtil.tokenFor(USER))
                .contentType("application/json")
                .when().post(BASE + "/" + ownerId + "/token/rotate")
                .then().statusCode(403);
    }

    @Test
    void legacyTokenWithoutVersionClaimRemainsAccepted() {
        // Pre-rotation tokens had no "tv" claim; they must keep working even when no
        // owner row exists for their subject.
        given().header("Authorization", "Bearer " + TestJwtUtil.tokenFor(USER))
                .when().get("/api/owners/" + USER + "/secret-sets")
                .then().statusCode(200);
    }
}
