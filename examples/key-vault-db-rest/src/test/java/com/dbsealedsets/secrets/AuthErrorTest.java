package com.dbsealedsets.secrets;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.extension.ExtendWith;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.UUID;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(DbResetExtension.class)
@QuarkusTest
public class AuthErrorTest {
    private UUID owner;
    private UUID other;

    @BeforeEach
    void freshIds() {
        owner = UuidV7.generate();
        other = UuidV7.generate();
    }

    @Test
    void noTokenGetsFullApiErrorContract() {
        // The HTTP authenticated policy on /api/* was removed: every request now reaches
        // AuthFilter, which fail-closes on a null principal with a complete ApiError
        // (requestId, security headers, Bearer challenge and AUTH_FAILED audit).
        io.restassured.response.Response response = given()
                .when().get("/api/owners/" + owner + "/secret-sets")
                .then().statusCode(401)
                .contentType(containsString("application/json"))
                .header("WWW-Authenticate", equalTo("Bearer"))
                .header("X-Request-Id", notNullValue())
                .header("X-Content-Type-Options", equalTo("nosniff"))
                .header("X-Frame-Options", equalTo("DENY"))
                .header("Cache-Control", containsString("no-store"))
                .header("Pragma", equalTo("no-cache"))
                .header("Strict-Transport-Security", containsString("max-age"))
                .header("Referrer-Policy", equalTo("no-referrer"))
                .header("Content-Security-Policy", containsString("default-src"))
                .body("error", equalTo("unauthorized"))
                .body("message", equalTo("Authentication required"))
                .body("requestId", notNullValue())
                .extract().response();

        String bodyRequestId = response.path("requestId");
        assertNotNull(bodyRequestId);
        assertFalse(bodyRequestId.isBlank());
        assertEquals(bodyRequestId, response.header("X-Request-Id"));
    }

    @Test
    void unauthorizedHasRequestIdBearerChallengeAndJsonBody() {
        String requestId = "req-unauthorized-1";
        given().header("X-Request-Id", requestId)
                .header("Authorization", "Bearer " + TestJwtUtil.tokenWithNonUuidSubject())
                .when().get("/api/owners/" + owner + "/secret-sets")
                .then().statusCode(401)
                .contentType(containsString("application/json"))
                .header("WWW-Authenticate", equalTo("Bearer"))
                .header("X-Request-Id", equalTo(requestId))
                .body("error", equalTo("unauthorized"))
                .body("requestId", equalTo(requestId));
    }

    @Test
    void invalidSignatureGetsFullApiErrorContract() {
        assertInvalidJwtGetsApiErrorContract(TestJwtUtil.badSignatureToken(owner), "signature");
    }

    @Test
    void expiredTokenGetsFullApiErrorContract() {
        assertInvalidJwtGetsApiErrorContract(TestJwtUtil.expiredToken(owner), "expired");
    }

    @Test
    void wrongIssuerGetsFullApiErrorContract() {
        assertInvalidJwtGetsApiErrorContract(TestJwtUtil.wrongIssuerToken(owner), "issuer");
    }

    @Test
    void wrongAudienceGetsFullApiErrorContract() {
        assertInvalidJwtGetsApiErrorContract(TestJwtUtil.wrongAudienceToken(owner), "audience");
    }

    private void assertInvalidJwtGetsApiErrorContract(String token, String forbiddenReason) {
        long before = authFailedCount();
        io.restassured.response.Response response = given()
                .header("Authorization", "Bearer " + token)
                .when().get("/api/owners/" + owner + "/secret-sets")
                .then().statusCode(401)
                .contentType(containsString("application/json"))
                .header("WWW-Authenticate", equalTo("Bearer"))
                .header("X-Request-Id", notNullValue())
                .header("X-Content-Type-Options", equalTo("nosniff"))
                .header("X-Frame-Options", equalTo("DENY"))
                .header("Cache-Control", containsString("no-store"))
                .header("Pragma", equalTo("no-cache"))
                .header("Strict-Transport-Security", containsString("max-age"))
                .header("Referrer-Policy", equalTo("no-referrer"))
                .header("Content-Security-Policy", containsString("default-src"))
                .body("error", equalTo("unauthorized"))
                .body("message", equalTo("Authentication required"))
                .body("requestId", notNullValue())
                .extract().response();

        // Proactive JWT validation runs before the JAX-RS request filters, so the caller's
        // X-Request-Id cannot be reused; the body and the response header must still agree.
        assertEquals(response.path("requestId"), response.header("X-Request-Id"));
        String raw = response.body().asString();
        assertFalse(raw.contains(token), "the token must never be echoed back");
        assertFalse(raw.toLowerCase(java.util.Locale.ROOT).contains(forbiddenReason),
                "the JWT failure reason must never leak: " + forbiddenReason);
        awaitAuthFailedAudit(before);
    }

    /** The mapper offloads the JDBC audit write off the event loop: allow it to land. */
    private void awaitAuthFailedAudit(long before) {
        long deadline = System.currentTimeMillis() + 3000L;
        long after = before;
        while (after <= before && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(25L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            after = authFailedCount();
        }
        assertTrue(after > before, "AUTH_FAILED must be audited for invalid JWTs");
    }

    private long authFailedCount() {
        Number total = given().header("Authorization", "Bearer " + TestJwtUtil.adminToken(owner))
                .when().get("/api/admin/audit?action=AUTH_FAILED&size=1")
                .then().statusCode(200).extract().path("total");
        return total == null ? 0L : total.longValue();
    }

    private static String tokenWithNonUuidSubject() {
        return TestJwtUtil.tokenWithNonUuidSubject();
    }

    @Test
    void crossOwnerForbiddenHasSameRequestIdEverywhere() {
        String requestId = "req-forbidden-2";
        given().header("X-Request-Id", requestId)
                .header("Authorization", "Bearer " + TestJwtUtil.tokenFor(owner))
                .when().get("/api/owners/" + other + "/secret-sets")
                .then().statusCode(403)
                .contentType(containsString("application/json"))
                .header("X-Request-Id", equalTo(requestId))
                .body("error", equalTo("forbidden"))
                .body("requestId", equalTo(requestId))
                .body("message", not(containsString("Owner mismatch")));
    }

    @Test
    void notFoundUsesApiErrorAndRequestId() {
        String requestId = "req-not-found-3";
        given().header("X-Request-Id", requestId)
                .header("Authorization", "Bearer " + TestJwtUtil.tokenFor(owner))
                .when().get("/api/owners/" + owner + "/secret-sets/" + UUID.randomUUID())
                .then().statusCode(404)
                .contentType(containsString("application/json"))
                .header("X-Request-Id", equalTo(requestId))
                .body("error", equalTo("not_found"))
                .body("requestId", equalTo(requestId));
    }

    @Test
    void securityHeadersArePresent() {
        // /q/openapi is served by a Vert.x route, outside the JAX-RS response filter chain.
        given().header("Authorization", "Bearer " + TestJwtUtil.tokenFor(owner))
                .when().get("/api/owners/" + owner + "/secret-sets")
                .then().statusCode(200)
                .header("X-Content-Type-Options", equalTo("nosniff"))
                .header("X-Frame-Options", equalTo("DENY"))
                .header("Cache-Control", containsString("no-store"))
                .header("Pragma", equalTo("no-cache"))
                .header("Strict-Transport-Security", containsString("max-age"))
                .header("Referrer-Policy", equalTo("no-referrer"))
                .header("Content-Security-Policy", containsString("default-src"));
    }

    @Test
    void oversizedRequestIdIsReplacedByUuid() {
        String tooLong = "x".repeat(65);
        String returned = given().header("X-Request-Id", tooLong)
                .header("Authorization", "Bearer " + TestJwtUtil.tokenFor(owner))
                .when().get("/api/owners/" + owner + "/secret-sets")
                .then().statusCode(200)
                .extract().header("X-Request-Id");
        assertNotEquals(tooLong, returned);
        assertDoesNotThrow(() -> UUID.fromString(returned));
    }

    @Test
    void unexpectedExceptionNeverLeaksDetailsToClient() {
        String requestId = "req-internal-4";
        Response response = mapperWithRequestId(requestId)
                .toResponse(new IllegalStateException("SECRET_INTERNAL_DETAIL_MUST_NOT_LEAK"));
        assertEquals(500, response.getStatus());
        assertEquals(MediaType.APPLICATION_JSON_TYPE, response.getMediaType());
        ApiError body = (ApiError) response.getEntity();
        assertEquals("internal", body.error());
        assertEquals("Internal server error", body.message());
        assertEquals(requestId, body.requestId());
        assertFalse(body.message().contains("SECRET_INTERNAL_DETAIL_MUST_NOT_LEAK"));
    }

    @Test
    void keyVersionUnsupportedMapsToConflict() {
        String requestId = "req-key-version-5";
        Response response = mapperWithRequestId(requestId).toResponse(new com.dbsealedsets.keyvaultdb.KeyVaultDbException(
                com.dbsealedsets.keyvaultdb.KeyVaultErrorCode.KEY_VERSION_UNSUPPORTED,
                "Stored key version is no longer supported"));
        assertEquals(409, response.getStatus());
        ApiError body = (ApiError) response.getEntity();
        assertEquals("key_version_unsupported", body.error());
        assertEquals("Key version is not supported", body.message());
        assertEquals(requestId, body.requestId());
    }

    @Test
    void typedLibraryCodesMapToStableResponses() {
        assertVaultMapping(com.dbsealedsets.keyvaultdb.KeyVaultErrorCode.NOT_FOUND_OR_DENIED,
                404, "not_found", "Resource not found");
        assertVaultMapping(com.dbsealedsets.keyvaultdb.KeyVaultErrorCode.VALIDATION,
                400, "validation", "Invalid request");
        assertVaultMapping(com.dbsealedsets.keyvaultdb.KeyVaultErrorCode.CONFLICT,
                409, "conflict", "Conflict");
        assertVaultMapping(com.dbsealedsets.keyvaultdb.KeyVaultErrorCode.TRANSIENT,
                503, "unavailable", "Service temporarily unavailable");
        assertVaultMapping(com.dbsealedsets.keyvaultdb.KeyVaultErrorCode.UNREADABLE,
                500, "internal", "Internal server error");
        assertVaultMapping(com.dbsealedsets.keyvaultdb.KeyVaultErrorCode.KEY_MISMATCH,
                500, "internal", "Internal server error");
        assertVaultMapping(com.dbsealedsets.keyvaultdb.KeyVaultErrorCode.INTERNAL,
                500, "internal", "Internal server error");
    }

    private static void assertVaultMapping(com.dbsealedsets.keyvaultdb.KeyVaultErrorCode code,
                                           int status, String error, String message) {
        String requestId = "req-vault-" + code.name().toLowerCase(java.util.Locale.ROOT);
        Response response = mapperWithRequestId(requestId).toResponse(
                new com.dbsealedsets.keyvaultdb.KeyVaultDbException(code, "SECRET_DETAIL_MUST_NOT_LEAK"));
        assertEquals(status, response.getStatus());
        ApiError body = (ApiError) response.getEntity();
        assertEquals(error, body.error());
        assertEquals(message, body.message());
        assertEquals(requestId, body.requestId());
        assertFalse(body.message().contains("SECRET_DETAIL_MUST_NOT_LEAK"));
    }

    private static GlobalExceptionMapper mapperWithRequestId(String requestId) {
        GlobalExceptionMapper mapper = new GlobalExceptionMapper();
        mapper.requestContext = (ContainerRequestContext) Proxy.newProxyInstance(
                ContainerRequestContext.class.getClassLoader(),
                new Class<?>[]{ContainerRequestContext.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getProperty" -> requestId;
                    case "setProperty" -> null;
                    default -> defaultValue(method.getReturnType());
                });
        return mapper;
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == char.class) return '\0';
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        return null;
    }
}
