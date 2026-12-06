package com.dbsealedsets.secrets;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.extension.ExtendWith;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.WebApplicationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThan;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@ExtendWith(DbResetExtension.class)
@QuarkusTest
public class AdminTokenRevocationTest {
    private static final String ISSUER = "java-db-sealed-sets-dev";
    private static final String AUDIENCE = "java-db-sealed-sets-dev";
    private static final UUID ZERO = UUID.fromString("00000000-0000-0000-0000-000000000000");
    private UUID admin;
    private UUID user;
    private static final String OWNERS = "/api/admin/owners";
    private static final String REVOKE = "/api/admin/tokens/revoke";
    private static final String REVOKE_ALL = "/api/admin/tokens/revoke-all";
    private static final String CONFIRM = "REVOKE_ALL_ADMIN_TOKENS";

    @Inject OwnerRepository owners;
    @Inject OwnerRefreshTokenRepository refreshTokens;
    @Inject RevokedTokenRepository revokedTokens;
    @Inject TokenRevocationStateRepository revocationStates;

    @BeforeEach
    void freshIds() {
        admin = UuidV7.generate();
        user = UuidV7.generate();
    }

    @BeforeEach
    @AfterEach
    @Transactional
    void reset() {
        owners.deleteAll();
        refreshTokens.deleteAll();
        revokedTokens.deleteAll();
        revocationStates.deleteAll();
    }

    private String adminToken() {
        return TestJwtUtil.adminToken(admin);
    }

    private Response createOwner() {
        return given().header("Authorization", "Bearer " + adminToken())
                .contentType("application/json")
                .when().post(OWNERS)
                .then().statusCode(201)
                .extract().response();
    }

    private static String claim(String token, String name) {
        try {
            String encoded = token.split("\\.")[1];
            JsonNode json = new ObjectMapper().readTree(Base64.getUrlDecoder().decode(encoded));
            return json.path(name).asText(null);
        } catch (Exception e) {
            throw new AssertionError("unable to decode JWT payload", e);
        }
    }

    private String adminTokenWithJti(String jti) {
        return TestJwtUtil.token(admin, java.util.List.of("admin"),
                java.time.Instant.now(), java.time.Instant.now().plusSeconds(600),
                null, jti);
    }

    /** A valid admin JWT with no iat claim, signed by the trusted key. */
    private String adminTokenWithoutIat() {
        return TestJwtUtil.tokenWithoutIat(admin, java.util.List.of("admin"));
    }

    private void revokeJti(String jti) {
        given().header("Authorization", "Bearer " + adminToken())
                .contentType("application/json")
                .body(Map.of("jti", jti, "reason", "test revocation"))
                .when().post(REVOKE)
                .then().statusCode(200)
                .body("jti", equalTo(jti))
                .body("revoked", equalTo(true));
    }

    @Test
    void revokingOwnerJtiRejectsThatOwnerToken() {
        Response created = createOwner();
        String ownerId = created.path("ownerId");
        String ownerToken = created.path("token");
        String jti = claim(ownerToken, "jti");

        revokeJti(jti);

        given().header("Authorization", "Bearer " + ownerToken)
                .when().get("/api/owners/" + ownerId + "/secret-sets")
                .then().statusCode(401)
                .header("WWW-Authenticate", equalTo("Bearer"))
                .body("error", equalTo("unauthorized"))
                .body("message", equalTo("Authentication required"));

        given().header("Authorization", "Bearer " + adminToken())
                .queryParam("action", "TOKEN_REVOKED")
                .when().get("/api/admin/audit")
                .then().statusCode(200)
                .body("items.size()", greaterThan(0))
                .body("items[0].actorOwnerId", equalTo(admin.toString()))
                .body("items[0].targetOwnerId", equalTo(ZERO.toString()));
    }

    @Test
    void revokingAdminJtiRejectsThatAdminToken() {
        String jti = UUID.randomUUID().toString();
        String token = adminTokenWithJti(jti);

        // Sanity check: the token works before revocation.
        given().header("Authorization", "Bearer " + token)
                .when().get("/api/admin/audit")
                .then().statusCode(200);

        revokeJti(jti);

        given().header("Authorization", "Bearer " + token)
                .when().get("/api/admin/audit")
                .then().statusCode(401)
                .body("error", equalTo("unauthorized"));

        // A different admin token is unaffected.
        given().header("Authorization", "Bearer " + adminToken())
                .when().get("/api/admin/audit")
                .then().statusCode(200);
    }

    @Test
    void revokeAllCutoffRejectsOldAdminTokenButAcceptsNewOnes() {
        Instant cutoff = Instant.now().minusSeconds(60);
        String oldAdmin = TestJwtUtil.token(admin, java.util.List.of("admin"),
                cutoff.minusSeconds(3600), Instant.now().plusSeconds(600),
                null, java.util.UUID.randomUUID().toString());

        // The old token is valid before the cutoff is stored.
        given().header("Authorization", "Bearer " + oldAdmin)
                .when().get("/api/admin/audit")
                .then().statusCode(200);

        Response ownerCreated = createOwner();
        String ownerId = ownerCreated.path("ownerId");
        String ownerToken = ownerCreated.path("token");

        given().header("Authorization", "Bearer " + adminToken())
                .contentType("application/json")
                .body(Map.of("confirm", CONFIRM, "issuedBefore", cutoff.toString()))
                .when().post(REVOKE_ALL)
                .then().statusCode(200)
                .body("revokedBefore", org.hamcrest.Matchers.notNullValue());

        given().header("Authorization", "Bearer " + oldAdmin)
                .when().get("/api/admin/audit")
                .then().statusCode(401)
                .header("WWW-Authenticate", equalTo("Bearer"))
                .body("error", equalTo("unauthorized"));

        // A token issued after the cutoff keeps working.
        given().header("Authorization", "Bearer " + adminToken())
                .when().get("/api/admin/audit")
                .then().statusCode(200);

        // The global admin cutoff must not touch owner tokens.
        given().header("Authorization", "Bearer " + ownerToken)
                .when().get("/api/owners/" + ownerId + "/secret-sets")
                .then().statusCode(200);
    }

    @Test
    void revokeAllDefaultsToNowAndInvalidatesExistingAdminTokens() {
        String oldAdmin = adminToken();

        given().header("Authorization", "Bearer " + adminToken())
                .contentType("application/json")
                .body(Map.of("confirm", CONFIRM))
                .when().post(REVOKE_ALL)
                .then().statusCode(200);

        given().header("Authorization", "Bearer " + oldAdmin)
                .when().get("/api/admin/audit")
                .then().statusCode(401);

        String freshAdmin = TestJwtUtil.token(admin, java.util.List.of("admin"),
                Instant.now().plusSeconds(5), Instant.now().plusSeconds(600),
                null, java.util.UUID.randomUUID().toString());
        given().header("Authorization", "Bearer " + freshAdmin)
                .when().get("/api/admin/audit")
                .then().statusCode(200);
    }

    @Test
    void revokeAllRejectsInvalidConfirmation() {
        given().header("Authorization", "Bearer " + adminToken())
                .contentType("application/json")
                .body(Map.of("confirm", "NOT_THE_CONFIRMATION"))
                .when().post(REVOKE_ALL)
                .then().statusCode(400)
                .body("error", equalTo("validation"));

        // No cutoff was stored: admin tokens still work.
        given().header("Authorization", "Bearer " + adminToken())
                .when().get("/api/admin/audit")
                .then().statusCode(200);
    }

    @Test
    void nonAdminCannotRevokeTokens() {
        String jti = UUID.randomUUID().toString();

        given().header("Authorization", "Bearer " + TestJwtUtil.tokenFor(user))
                .contentType("application/json")
                .body(Map.of("jti", jti, "reason", "not allowed"))
                .when().post(REVOKE)
                .then().statusCode(403);

        given().header("Authorization", "Bearer " + TestJwtUtil.tokenFor(user))
                .contentType("application/json")
                .body(Map.of("confirm", CONFIRM))
                .when().post(REVOKE_ALL)
                .then().statusCode(403);
    }

    @Test
    void nullRevocationRequestBodiesAreRejected() {
        AdminTokenResource resource = new AdminTokenResource();
        assertThrows(BadRequestException.class, () -> resource.revoke(null));
        assertThrows(BadRequestException.class, () -> resource.revokeAll(null));
    }

    @Test
    void authGuardErrorsKeepAStableApiErrorContract() {
        GlobalExceptionMapper mapper = new GlobalExceptionMapper();
        mapper.requestContext = null;

        jakarta.ws.rs.core.Response forbidden = mapper.toResponse(new ForbiddenException("denied"));
        assertEquals(403, forbidden.getStatus());
        assertEquals("forbidden", ((ApiError) forbidden.getEntity()).error());

        jakarta.ws.rs.core.Response generic = mapper.toResponse(
                new WebApplicationException(jakarta.ws.rs.core.Response.status(418).build()));
        assertEquals(418, generic.getStatus());
        assertEquals("internal", ((ApiError) generic.getEntity()).error());
    }

    @Test
    void adminTokenWithoutIatIsRejectedOnceCutoffExists() {
        Instant cutoff = Instant.now().minusSeconds(60);
        given().header("Authorization", "Bearer " + adminToken())
                .contentType("application/json")
                .body(Map.of("confirm", CONFIRM, "issuedBefore", cutoff.toString()))
                .when().post(REVOKE_ALL)
                .then().statusCode(200);

        given().header("Authorization", "Bearer " + adminTokenWithoutIat())
                .when().get("/api/admin/audit")
                .then().statusCode(401)
                .body("error", equalTo("unauthorized"));
    }
}
