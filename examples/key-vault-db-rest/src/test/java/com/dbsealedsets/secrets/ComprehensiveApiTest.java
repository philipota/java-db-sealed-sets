package com.dbsealedsets.secrets;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

@ExtendWith(DbResetExtension.class)
@QuarkusTest
public class ComprehensiveApiTest {
    private UUID owner;
    private UUID otherOwner;

    @BeforeEach
    void freshOwner() {
        owner = UuidV7.generate();
        otherOwner = UuidV7.generate();
    }

    private String token() { return TestJwtUtil.tokenFor(owner); }
    private String adminToken() { return TestJwtUtil.adminToken(owner); }

    @Test
    void fullCrudFlow() {
        String token = token();
        String id = given().contentType("application/json")
            .header("Authorization", "Bearer " + token)
            .body("{\"secrets\":{\"user\":\"svc_a\",\"password\":\"passA\"}}")
            .when().post("/api/owners/" + owner + "/secret-sets")
            .then().statusCode(200)
            .body("name", equalTo("default"))
            .extract().path("id");

        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + owner + "/secret-sets")
            .then().statusCode(200)
            .body("items.size()", equalTo(1));

        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + owner + "/secret-sets/count")
            .then().statusCode(200)
            .body("count", equalTo(1));

        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + owner + "/secret-sets/" + id)
            .then().statusCode(200)
            .body("password", equalTo("passA"));

        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + owner + "/secret-sets/" + id + "/entries/password")
            .then().statusCode(200)
            .body("password", equalTo("passA"));

        given().header("Authorization", "Bearer " + token)
            .contentType("application/json")
            .body("{\"secrets\":{\"user\":\"svc_a\",\"password\":\"newPass\"}}")
            .when().put("/api/owners/" + owner + "/secret-sets/" + id)
            .then().statusCode(200)
            .body("status", equalTo("saved"));

        given().header("Authorization", "Bearer " + token)
            .contentType("application/json")
            .body("{\"value\":\"v\"}")
            .when().put("/api/owners/" + owner + "/secret-sets/" + id + "/entries/toto")
            .then().statusCode(200)
            .body("status", equalTo("saved"));

        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + owner + "/secret-sets/" + id + "/entries/toto")
            .then().statusCode(200)
            .body("toto", equalTo("v"));

        given().header("Authorization", "Bearer " + token)
            .when().delete("/api/owners/" + owner + "/secret-sets/" + id + "/entries/toto")
            .then().statusCode(200)
            .body("existed", equalTo("true"));

        given().header("Authorization", "Bearer " + token)
            .when().delete("/api/owners/" + owner + "/secret-sets/" + id)
            .then().statusCode(200)
            .body("status", equalTo("deleted"));

        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + owner + "/secret-sets/" + id)
            .then().statusCode(404);
    }

    @Test
    void bulkCreate() {
        String token = token();
        given().header("Authorization", "Bearer " + token)
            .contentType("application/json")
            .body("{\"db-prod\":{\"password\":\"p1\"},\"stripe\":{\"api-key\":\"k1\"}}")
            .when().post("/api/owners/" + owner + "/secret-sets/bulk")
            .then().statusCode(200)
            .body("size()", equalTo(2));

        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + owner + "/secret-sets/count")
            .then().statusCode(200)
            .body("count", equalTo(2));
    }

    @Test
    void pagination() {
        String token = token();
        for (int i = 0; i < 25; i++) {
            given().header("Authorization", "Bearer " + token)
                .contentType("application/json")
                .body("{\"secrets\":{\"k\":\"v\"}}")
                .when().post("/api/owners/" + owner + "/secret-sets")
                .then().statusCode(200);
        }

        given().header("Authorization", "Bearer " + token)
            .queryParam("page", 0).queryParam("size", 10)
            .when().get("/api/owners/" + owner + "/secret-sets")
            .then().statusCode(200)
            .body("items.size()", equalTo(10))
            .body("total", equalTo(25))
            .body("totalPages", equalTo(3))
            .body("hasNext", equalTo(true));

        given().header("Authorization", "Bearer " + token)
            .queryParam("page", 2).queryParam("size", 10)
            .when().get("/api/owners/" + owner + "/secret-sets")
            .then().statusCode(200)
            .body("items.size()", equalTo(5));

        given().header("Authorization", "Bearer " + token)
            .queryParam("size", 101)
            .when().get("/api/owners/" + owner + "/secret-sets")
            .then().statusCode(400);

        given().header("Authorization", "Bearer " + token)
            .queryParam("page", -1)
            .when().get("/api/owners/" + owner + "/secret-sets")
            .then().statusCode(400);

        given().header("Authorization", "Bearer " + token)
            .queryParam("sort", "bad")
            .when().get("/api/owners/" + owner + "/secret-sets")
            .then().statusCode(400);
    }

    @Test
    void deleteEntryExisted() {
        String token = token();
        String id = given().contentType("application/json")
            .header("Authorization", "Bearer " + token)
            .body("{\"secrets\":{\"toto\":\"v\"}}")
            .when().post("/api/owners/" + owner + "/secret-sets")
            .then().statusCode(200)
            .extract().path("id");

        given().header("Authorization", "Bearer " + token)
            .when().delete("/api/owners/" + owner + "/secret-sets/" + id + "/entries/toto")
            .then().statusCode(200)
            .body("existed", equalTo("true"));

        given().header("Authorization", "Bearer " + token)
            .when().delete("/api/owners/" + owner + "/secret-sets/" + id + "/entries/toto")
            .then().statusCode(200)
            .body("existed", equalTo("false"));
    }

    @Test
    void rotationStatus() {
        String token = token();
        given().header("Authorization", "Bearer " + token)
            .contentType("application/json")
            .body("{\"secrets\":{\"k\":\"v\"}}")
            .when().post("/api/owners/" + owner + "/secret-sets")
            .then().statusCode(200);

        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + owner + "/secret-sets/rotation/status")
            .then().statusCode(200)
            .body("currentVersion", equalTo(2))
            .body("needsRotation", equalTo(0));
    }

    @Test
    void rotationIdempotent() {
        String token = token();
        given().header("Authorization", "Bearer " + token)
            .contentType("application/json")
            .body("{\"secrets\":{\"k\":\"v\"}}")
            .when().post("/api/owners/" + owner + "/secret-sets")
            .then().statusCode(200);

        given().header("Authorization", "Bearer " + token)
            .when().post("/api/owners/" + owner + "/secret-sets/rotation")
            .then().statusCode(200)
            .body("rotated", equalTo(0))
            .body("skipped", equalTo(1));
    }

    @Test
    void auditOwner() {
        String token = token();
        given().header("Authorization", "Bearer " + token)
            .contentType("application/json")
            .body("{\"secrets\":{\"k\":\"v\"}}")
            .when().post("/api/owners/" + owner + "/secret-sets")
            .then().statusCode(200);

        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + owner + "/audit")
            .then().statusCode(200)
            .body("items.size()", greaterThan(0));
    }

    @Test
    void errorHandling() {
        String token = token();
        UUID unknown = UUID.randomUUID();
        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + owner + "/secret-sets/" + unknown)
            .then().statusCode(404)
            .body("error", equalTo("not_found"));

        given().header("Authorization", "Bearer " + token)
            .contentType("application/json")
            .queryParam("name", "")
            .body("{\"secrets\":{\"k\":\"v\"}}")
            .when().post("/api/owners/" + owner + "/secret-sets")
            .then().statusCode(400);

        given().when().get("/api/owners/" + owner + "/secret-sets")
            .then().statusCode(401);
    }

    @Test
    void crossOwnerForbidden() {
        String tokenA = TestJwtUtil.tokenFor(owner);
        given().header("Authorization", "Bearer " + tokenA)
            .when().get("/api/owners/" + otherOwner + "/secret-sets")
            .then().statusCode(403);
    }
}