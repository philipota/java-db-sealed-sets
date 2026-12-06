package com.dbsealedsets.secrets;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.extension.ExtendWith;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThan;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@ExtendWith(DbResetExtension.class)
@QuarkusTest
public class OwnerResourceTest {
    private static final String BASE = "/api/admin/owners";

    @Inject OwnerRepository owners;

    private UUID admin;
    private UUID user;

    @BeforeEach
    void freshIds() {
        admin = UuidV7.generate();
        user = UuidV7.generate();
    }

    /** Only these two test classes create owner rows; start each test from an empty table. */
    @BeforeEach
    @AfterEach
    @Transactional
    void resetOwners() {
        owners.deleteAll();
    }

    private String adminToken() {
        return TestJwtUtil.adminToken(admin);
    }

    private Response createOwnerResponse() {
        return given().header("Authorization", "Bearer " + adminToken())
                .contentType("application/json")
                .when().post(BASE)
                .then().statusCode(201)
                .extract().response();
    }

    private String createOwner() {
        return createOwnerResponse().path("ownerId");
    }

    @Test
    void createOwnerReturnsUuidV7BearerTokenAndTtl() {
        Response response = createOwnerResponse();
        String ownerId = response.path("ownerId");
        String token = response.path("token");

        assertEquals(7, UUID.fromString(ownerId).version(), "owner id must be UUIDv7");
        assertNotNull(token);
        assertFalse(token.isBlank(), "a non-empty JWT must be returned at creation");
        assertEquals("Bearer", response.path("tokenType"));
        assertEquals(3600L, ((Number) response.path("expiresIn")).longValue());
        assertNotNull(response.path("createdAt"));

        given().header("Authorization", "Bearer " + adminToken())
                .queryParam("owner", ownerId)
                .queryParam("action", "OWNER_CREATED")
                .when().get("/api/admin/audit")
                .then().statusCode(200)
                .body("items.size()", greaterThan(0))
                .body("items[0].actorOwnerId", equalTo(admin.toString()))
                .body("items[0].targetOwnerId", equalTo(ownerId));
    }

    @Test
    void issuedTokenAuthenticatesOwnerEndpoints() {
        Response response = createOwnerResponse();
        String ownerId = response.path("ownerId");
        String token = response.path("token");

        given().header("Authorization", "Bearer " + token)
                .when().get("/api/owners/" + ownerId + "/secret-sets")
                .then().statusCode(200);
    }

    @Test
    void issuedTokenIsNotAnAdminToken() {
        String token = createOwnerResponse().path("token");

        given().header("Authorization", "Bearer " + token)
                .when().get("/api/admin/audit")
                .then().statusCode(403);
    }

    @Test
    void listOwnersReportsSetCount() {
        String ownerId = createOwner();
        String base = "/api/owners/" + ownerId + "/secret-sets";
        for (int i = 0; i < 2; i++) {
            given().header("Authorization", "Bearer " + adminToken())
                    .contentType("application/json")
                    .queryParam("name", "set-" + i)
                    .body("{\"secrets\":{\"k\":\"v\"}}")
                    .when().post(base)
                    .then().statusCode(200);
        }

        List<Map<String, Object>> items = given().header("Authorization", "Bearer " + adminToken())
                .queryParam("size", 100)
                .when().get(BASE)
                .then().statusCode(200)
                .extract().path("items");
        long setCount = items.stream()
                .filter(item -> ownerId.equals(item.get("ownerId")))
                .mapToLong(item -> ((Number) item.get("setCount")).longValue())
                .findFirst().orElse(-1L);
        assertEquals(2L, setCount, "the owner list must count both sets in one grouped query");
    }

    @Test
    void listOwnersPaginates() {
        for (int i = 0; i < 3; i++) createOwner();

        given().header("Authorization", "Bearer " + adminToken())
                .queryParam("page", 0).queryParam("size", 2)
                .when().get(BASE)
                .then().statusCode(200)
                .body("items.size()", equalTo(2))
                .body("total", equalTo(3))
                .body("totalPages", equalTo(2))
                .body("hasNext", equalTo(true))
                .body("hasPrevious", equalTo(false));

        given().header("Authorization", "Bearer " + adminToken())
                .queryParam("page", 1).queryParam("size", 2)
                .when().get(BASE)
                .then().statusCode(200)
                .body("items.size()", equalTo(1))
                .body("total", equalTo(3))
                .body("hasNext", equalTo(false))
                .body("hasPrevious", equalTo(true));
    }

    @Test
    void nonAdminCannotCreateOrListOwners() {
        String userToken = TestJwtUtil.tokenFor(user);
        given().header("Authorization", "Bearer " + userToken)
                .contentType("application/json")
                .when().post(BASE)
                .then().statusCode(403);
        given().header("Authorization", "Bearer " + userToken)
                .when().get(BASE)
                .then().statusCode(403);
    }

    @Test
    void missingTokenIsUnauthorized() {
        given().contentType("application/json").when().post(BASE).then().statusCode(401);
        given().when().get(BASE).then().statusCode(401);
    }

    @Test
    void invalidPagingIsRejected() {
        given().header("Authorization", "Bearer " + adminToken())
                .queryParam("page", -1).when().get(BASE).then().statusCode(400);
        given().header("Authorization", "Bearer " + adminToken())
                .queryParam("size", 0).when().get(BASE).then().statusCode(400);
        given().header("Authorization", "Bearer " + adminToken())
                .queryParam("size", 101).when().get(BASE).then().statusCode(400);
    }

    @Test
    void tokenCanBeReissuedOnlyForExistingOwner() {
        String ownerId = createOwner();

        given().header("Authorization", "Bearer " + adminToken())
                .contentType("application/json")
                .when().post(BASE + "/" + ownerId + "/token")
                .then().statusCode(201)
                .body("ownerId", equalTo(ownerId))
                .body("tokenType", equalTo("Bearer"))
                .body("expiresIn", equalTo(3600));

        given().header("Authorization", "Bearer " + adminToken())
                .queryParam("owner", ownerId)
                .queryParam("action", "OWNER_TOKEN_ISSUED")
                .when().get("/api/admin/audit")
                .then().statusCode(200)
                .body("items.size()", greaterThan(0))
                .body("items[0].action", equalTo("OWNER_TOKEN_ISSUED"))
                .body("items[0].actorOwnerId", equalTo(admin.toString()))
                .body("items[0].targetOwnerId", equalTo(ownerId));

        String missingOwner = UUID.randomUUID().toString();
        given().header("Authorization", "Bearer " + adminToken())
                .contentType("application/json")
                .when().post(BASE + "/" + missingOwner + "/token")
                .then().statusCode(404);

        // A failed issuance must not be recorded as a success.
        given().header("Authorization", "Bearer " + adminToken())
                .queryParam("owner", missingOwner)
                .queryParam("action", "OWNER_TOKEN_ISSUED")
                .when().get("/api/admin/audit")
                .then().statusCode(200)
                .body("items.size()", equalTo(0));
    }
}
