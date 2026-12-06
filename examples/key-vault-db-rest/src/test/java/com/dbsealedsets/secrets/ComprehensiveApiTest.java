package com.dbsealedsets.secrets;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import java.util.UUID;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

@QuarkusTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
public class ComprehensiveApiTest {
    static final UUID OWNER = UUID.fromString("11111111-2222-3333-4444-555555555555");
    static final UUID OTHER_OWNER = UUID.fromString("22222222-3333-4444-5555-666666666666");

    @Inject
    SecretSetService svc;

    @BeforeEach
    void cleanup() {
        try { svc.deleteAllSets(OWNER); } catch (Exception ignored) {}
        try { svc.deleteAllSets(OTHER_OWNER); } catch (Exception ignored) {}
    }

    @AfterEach
    void cleanupAfter() {
        try { svc.deleteAllSets(OWNER); } catch (Exception ignored) {}
        try { svc.deleteAllSets(OTHER_OWNER); } catch (Exception ignored) {}
    }

    private String token() { return TestJwtUtil.tokenFor(OWNER); }
    private String adminToken() { return TestJwtUtil.adminToken(OWNER); }

    @Test @Order(1)
    void fullCrudFlow() {
        String token = token();
        String id = given().contentType("application/json")
            .header("Authorization", "Bearer " + token)
            .body("{\"secrets\":{\"user\":\"svc_a\",\"password\":\"passA\"}}")
            .when().post("/api/owners/" + OWNER + "/secret-sets")
            .then().statusCode(200)
            .body("name", equalTo("default"))
            .extract().path("id");

        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + OWNER + "/secret-sets")
            .then().statusCode(200)
            .body("items.size()", equalTo(1));

        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + OWNER + "/secret-sets/count")
            .then().statusCode(200)
            .body("count", equalTo(1));

        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + OWNER + "/secret-sets/" + id)
            .then().statusCode(200)
            .body("password", equalTo("passA"));

        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + OWNER + "/secret-sets/" + id + "/entries/password")
            .then().statusCode(200)
            .body("password", equalTo("passA"));

        given().header("Authorization", "Bearer " + token)
            .contentType("application/json")
            .body("{\"secrets\":{\"user\":\"svc_a\",\"password\":\"newPass\"}}")
            .when().put("/api/owners/" + OWNER + "/secret-sets/" + id)
            .then().statusCode(200)
            .body("status", equalTo("saved"));

        given().header("Authorization", "Bearer " + token)
            .contentType("application/json")
            .body("{\"value\":\"v\"}")
            .when().put("/api/owners/" + OWNER + "/secret-sets/" + id + "/entries/toto")
            .then().statusCode(200)
            .body("status", equalTo("saved"));

        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + OWNER + "/secret-sets/" + id + "/entries/toto")
            .then().statusCode(200)
            .body("toto", equalTo("v"));

        given().header("Authorization", "Bearer " + token)
            .when().delete("/api/owners/" + OWNER + "/secret-sets/" + id + "/entries/toto")
            .then().statusCode(200)
            .body("existed", equalTo("true"));

        given().header("Authorization", "Bearer " + token)
            .when().delete("/api/owners/" + OWNER + "/secret-sets/" + id)
            .then().statusCode(200)
            .body("status", equalTo("deleted"));

        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + OWNER + "/secret-sets/" + id)
            .then().statusCode(404);
    }

    @Test @Order(2)
    void bulkCreate() {
        String token = token();
        given().header("Authorization", "Bearer " + token)
            .contentType("application/json")
            .body("{\"db-prod\":{\"password\":\"p1\"},\"stripe\":{\"api-key\":\"k1\"}}")
            .when().post("/api/owners/" + OWNER + "/secret-sets/bulk")
            .then().statusCode(200)
            .body("size()", equalTo(2));

        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + OWNER + "/secret-sets/count")
            .then().statusCode(200)
            .body("count", equalTo(2));
    }

    @Test @Order(3)
    void pagination() {
        String token = token();
        for (int i = 0; i < 25; i++) {
            given().header("Authorization", "Bearer " + token)
                .contentType("application/json")
                .body("{\"secrets\":{\"k\":\"v\"}}")
                .when().post("/api/owners/" + OWNER + "/secret-sets")
                .then().statusCode(200);
        }

        given().header("Authorization", "Bearer " + token)
            .queryParam("page", 0).queryParam("size", 10)
            .when().get("/api/owners/" + OWNER + "/secret-sets")
            .then().statusCode(200)
            .body("items.size()", equalTo(10))
            .body("total", equalTo(25))
            .body("totalPages", equalTo(3))
            .body("hasNext", equalTo(true));

        given().header("Authorization", "Bearer " + token)
            .queryParam("page", 2).queryParam("size", 10)
            .when().get("/api/owners/" + OWNER + "/secret-sets")
            .then().statusCode(200)
            .body("items.size()", equalTo(5));

        given().header("Authorization", "Bearer " + token)
            .queryParam("size", 101)
            .when().get("/api/owners/" + OWNER + "/secret-sets")
            .then().statusCode(400);

        given().header("Authorization", "Bearer " + token)
            .queryParam("page", -1)
            .when().get("/api/owners/" + OWNER + "/secret-sets")
            .then().statusCode(400);

        given().header("Authorization", "Bearer " + token)
            .queryParam("sort", "bad")
            .when().get("/api/owners/" + OWNER + "/secret-sets")
            .then().statusCode(400);
    }

    @Test @Order(4)
    void deleteEntryExisted() {
        String token = token();
        String id = given().contentType("application/json")
            .header("Authorization", "Bearer " + token)
            .body("{\"secrets\":{\"toto\":\"v\"}}")
            .when().post("/api/owners/" + OWNER + "/secret-sets")
            .then().statusCode(200)
            .extract().path("id");

        given().header("Authorization", "Bearer " + token)
            .when().delete("/api/owners/" + OWNER + "/secret-sets/" + id + "/entries/toto")
            .then().statusCode(200)
            .body("existed", equalTo("true"));

        given().header("Authorization", "Bearer " + token)
            .when().delete("/api/owners/" + OWNER + "/secret-sets/" + id + "/entries/toto")
            .then().statusCode(200)
            .body("existed", equalTo("false"));
    }

    @Test @Order(5)
    void rotationStatus() {
        String token = token();
        given().header("Authorization", "Bearer " + token)
            .contentType("application/json")
            .body("{\"secrets\":{\"k\":\"v\"}}")
            .when().post("/api/owners/" + OWNER + "/secret-sets")
            .then().statusCode(200);

        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + OWNER + "/secret-sets/rotation/status")
            .then().statusCode(200)
            .body("currentVersion", equalTo(2))
            .body("needsRotation", equalTo(0));
    }

    @Test @Order(6)
    void rotationIdempotent() {
        String token = token();
        given().header("Authorization", "Bearer " + token)
            .contentType("application/json")
            .body("{\"secrets\":{\"k\":\"v\"}}")
            .when().post("/api/owners/" + OWNER + "/secret-sets")
            .then().statusCode(200);

        given().header("Authorization", "Bearer " + token)
            .when().post("/api/owners/" + OWNER + "/secret-sets/rotation")
            .then().statusCode(200)
            .body("rotated", equalTo(0))
            .body("skipped", equalTo(1));
    }

    @Test @Order(7)
    void auditOwner() {
        String token = token();
        given().header("Authorization", "Bearer " + token)
            .contentType("application/json")
            .body("{\"secrets\":{\"k\":\"v\"}}")
            .when().post("/api/owners/" + OWNER + "/secret-sets")
            .then().statusCode(200);

        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + OWNER + "/audit")
            .then().statusCode(200)
            .body("items.size()", greaterThan(0));
    }

    @Test @Order(8)
    void errorHandling() {
        String token = token();
        UUID unknown = UUID.randomUUID();
        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + OWNER + "/secret-sets/" + unknown)
            .then().statusCode(404)
            .body("error", equalTo("not_found"));

        given().header("Authorization", "Bearer " + token)
            .contentType("application/json")
            .queryParam("name", "")
            .body("{\"secrets\":{\"k\":\"v\"}}")
            .when().post("/api/owners/" + OWNER + "/secret-sets")
            .then().statusCode(400);

        given().when().get("/api/owners/" + OWNER + "/secret-sets")
            .then().statusCode(401);
    }

    @Test @Order(9)
    void crossOwnerForbidden() {
        String tokenA = TestJwtUtil.tokenFor(OWNER);
        given().header("Authorization", "Bearer " + tokenA)
            .when().get("/api/owners/" + OTHER_OWNER + "/secret-sets")
            .then().statusCode(403);
    }
}