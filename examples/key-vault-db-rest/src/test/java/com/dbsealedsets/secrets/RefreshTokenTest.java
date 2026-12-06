package com.dbsealedsets.secrets;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.extension.ExtendWith;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThan;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ExtendWith(DbResetExtension.class)
@QuarkusTest
public class RefreshTokenTest {
    private static final String BASE = "/api/admin/owners";
    private static final String REFRESH = "/api/auth/refresh";

    private UUID admin;

    @Inject OwnerRepository owners;
    @Inject OwnerRefreshTokenRepository refreshTokens;
    @Inject RevokedTokenRepository revokedTokens;
    @Inject TokenRevocationStateRepository revocationStates;

    @BeforeEach
    void freshIds() {
        admin = UuidV7.generate();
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
                .when().post(BASE)
                .then().statusCode(201)
                .extract().response();
    }

    private static Response refresh(String refreshToken) {
        return given().contentType("application/json")
                .body(Map.of("refreshToken", refreshToken))
                .when().post(REFRESH);
    }

    private static JsonNode payload(String token) {
        try {
            String encoded = token.split("\\.")[1];
            return new ObjectMapper().readTree(Base64.getUrlDecoder().decode(encoded));
        } catch (Exception e) {
            throw new AssertionError("unable to decode JWT payload", e);
        }
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void expireRefreshToken(String raw) {
        QuarkusTransaction.requiringNew().run(() -> {
            OwnerRefreshToken row = refreshTokens.findByHash(sha256(raw)).orElseThrow();
            row.expiresAt = OffsetDateTime.now().minusSeconds(5);
        });
    }

    private void bumpOwnerTokenVersion(String ownerId) {
        QuarkusTransaction.requiringNew().run(() -> {
            Owner owner = owners.find("id", UUID.fromString(ownerId)).firstResultOptional().orElseThrow();
            owner.tokenVersion = owner.tokenVersion + 1;
        });
    }

    @Test
    void validRefreshRotatesBothTokensAndNewAccessTokenAuthenticates() {
        Response created = createOwner();
        String ownerId = created.path("ownerId");
        String originalAccess = created.path("token");
        String originalRefresh = created.path("refreshToken");
        assertNotNull(originalRefresh, "owner creation must return a refresh token");

        Response refreshed = refresh(originalRefresh).then()
                .statusCode(200)
                .body("tokenType", equalTo("Bearer"))
                .body("expiresIn", equalTo(3600))
                .extract().response();

        String newAccess = refreshed.path("token");
        String newRefresh = refreshed.path("refreshToken");
        assertNotEquals(originalAccess, newAccess);
        assertNotEquals(originalRefresh, newRefresh);

        given().header("Authorization", "Bearer " + newAccess)
                .when().get("/api/owners/" + ownerId + "/secret-sets")
                .then().statusCode(200);
    }

    @Test
    void missingOrBlankRefreshTokenIsRejectedWithoutServerError() {
        given().contentType("application/json")
                .body("{}")
                .when().post(REFRESH)
                .then().statusCode(401)
                .header("WWW-Authenticate", equalTo("Bearer"))
                .body("error", equalTo("unauthorized"))
                .body("message", equalTo("Authentication required"));

        given().contentType("application/json")
                .body(Map.of("refreshToken", "   "))
                .when().post(REFRESH)
                .then().statusCode(401)
                .body("error", equalTo("unauthorized"));
    }

    @Test
    void refreshEndpointIsPublicAndNeedsNoBearerToken() {
        String originalRefresh = createOwner().path("refreshToken");

        // No Authorization header at all: the refresh token in the body is the credential.
        refresh(originalRefresh).then()
                .statusCode(200)
                .body("token", org.hamcrest.Matchers.notNullValue())
                .body("refreshToken", org.hamcrest.Matchers.notNullValue());
    }

    @Test
    void reusedRefreshTokenIsRejectedAndRevokesTheWholeFamily() {
        Response created = createOwner();
        String ownerId = created.path("ownerId");
        String oldAccess = created.path("token");
        String firstRefresh = created.path("refreshToken");

        String secondRefresh = refresh(firstRefresh).then()
                .statusCode(200)
                .extract().path("refreshToken");

        // Second use of the already rotated token is a reuse.
        refresh(firstRefresh).then()
                .statusCode(401)
                .header("WWW-Authenticate", equalTo("Bearer"))
                .body("error", equalTo("unauthorized"))
                .body("message", equalTo("Authentication required"));

        // Reuse revokes the whole family: the still-unused successor is now dead too.
        refresh(secondRefresh).then()
                .statusCode(401)
                .body("error", equalTo("unauthorized"));

        // token_version was bumped, so access tokens from the old family are revoked.
        given().header("Authorization", "Bearer " + oldAccess)
                .when().get("/api/owners/" + ownerId + "/secret-sets")
                .then().statusCode(401);

        given().header("Authorization", "Bearer " + adminToken())
                .queryParam("owner", ownerId)
                .queryParam("action", "REFRESH_TOKEN_REUSED")
                .when().get("/api/admin/audit")
                .then().statusCode(200)
                .body("items.size()", greaterThan(0))
                .body("items[0].action", equalTo("REFRESH_TOKEN_REUSED"))
                .body("items[0].targetOwnerId", equalTo(ownerId));
    }

    @Test
    void unknownRefreshTokenIsRejectedAndAudited() {
        String unknown = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("this-is-not-a-known-refresh-token".getBytes(StandardCharsets.UTF_8));

        refresh(unknown).then()
                .statusCode(401)
                .header("WWW-Authenticate", equalTo("Bearer"))
                .body("error", equalTo("unauthorized"))
                .body("message", equalTo("Authentication required"));

        given().header("Authorization", "Bearer " + adminToken())
                .queryParam("action", "AUTH_FAILED")
                .when().get("/api/admin/audit")
                .then().statusCode(200)
                .body("items.size()", greaterThan(0))
                .body("items[0].detail", equalTo("invalid_refresh_token"));
    }

    @Test
    void expiredRefreshTokenIsRejected() {
        String raw = createOwner().path("refreshToken");
        expireRefreshToken(raw);

        refresh(raw).then()
                .statusCode(401)
                .body("error", equalTo("unauthorized"));
    }

    @Test
    void refreshTokenIsRejectedWhenOwnerTokenVersionChanged() {
        Response created = createOwner();
        String ownerId = created.path("ownerId");
        String raw = created.path("refreshToken");

        bumpOwnerTokenVersion(ownerId);

        refresh(raw).then()
                .statusCode(401)
                .body("error", equalTo("unauthorized"));

        // A version mismatch is not a reuse: it does not create a REFRESH_TOKEN_REUSED event.
        given().header("Authorization", "Bearer " + adminToken())
                .queryParam("owner", ownerId)
                .queryParam("action", "REFRESH_TOKEN_REUSED")
                .when().get("/api/admin/audit")
                .then().statusCode(200)
                .body("items.size()", equalTo(0));
    }

    @Test
    void reissueAndRotateReturnRefreshTokensAndReplaceTheFamily() {
        Response created = createOwner();
        String ownerId = created.path("ownerId");
        String createdRefresh = created.path("refreshToken");

        String reissuedRefresh = given().header("Authorization", "Bearer " + adminToken())
                .contentType("application/json")
                .when().post(BASE + "/" + ownerId + "/token")
                .then().statusCode(201)
                .body("tokenType", equalTo("Bearer"))
                .body("expiresIn", equalTo(3600))
                .extract().path("refreshToken");
        assertNotEquals(createdRefresh, reissuedRefresh);

        String rotatedRefresh = given().header("Authorization", "Bearer " + adminToken())
                .contentType("application/json")
                .when().post(BASE + "/" + ownerId + "/token/rotate")
                .then().statusCode(201)
                .extract().path("refreshToken");
        assertNotEquals(reissuedRefresh, rotatedRefresh);

        // Re-issue revoked the previous refresh family without bumping tv; the new one works.
        refresh(rotatedRefresh).then().statusCode(200);
    }

    @Test
    void concurrentRefreshOfSameTokenYieldsOneSuccessAndOne401() throws Exception {
        String raw = createOwner().path("refreshToken");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Response> responses = Collections.synchronizedList(new ArrayList<>());
        List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());

        for (int i = 0; i < 2; i++) {
            pool.submit(() -> {
                try {
                    ready.countDown();
                    start.await();
                    responses.add(refresh(raw));
                } catch (Throwable t) {
                    errors.add(t);
                }
            });
        }
        ready.await();
        start.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS), "worker threads did not finish");
        assertTrue(errors.isEmpty(), "unexpected exception leaked: " + errors);

        long successes = responses.stream().filter(r -> r.statusCode() == 200).count();
        long unauthorized = responses.stream().filter(r -> r.statusCode() == 401).count();
        assertEquals(1, successes, "expected exactly one 200; statuses="
                + responses.stream().map(Response::statusCode).toList());
        assertEquals(1, unauthorized, "expected exactly one 401; statuses="
                + responses.stream().map(Response::statusCode).toList());
    }

    @Test
    void reusedRefreshTokenRevokesFreshlyIssuedSuccessorToo() {
        Response created = createOwner();
        String firstRefresh = created.path("refreshToken");

        String successorRefresh = refresh(firstRefresh).then()
                .statusCode(200)
                .extract().path("refreshToken");

        // Reuse of the already rotated token revokes the whole family.
        refresh(firstRefresh).then().statusCode(401);

        // The freshly issued successor is now dead too.
        refresh(successorRefresh).then().statusCode(401);
    }
}
