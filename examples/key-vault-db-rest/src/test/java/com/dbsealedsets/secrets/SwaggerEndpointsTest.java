package com.dbsealedsets.secrets;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import java.util.UUID;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

@QuarkusTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
public class SwaggerEndpointsTest {
    static final UUID OWNER = UUID.fromString("11111111-2222-3333-4444-555555555555");

    @Inject
    SecretSetService svc;

    @BeforeEach
    void cleanup() {
        try { svc.deleteAllSets(OWNER); } catch (Exception ignored) {}
    }

    private String token() { return TestJwtUtil.tokenFor(OWNER); }
    private String adminToken() { return TestJwtUtil.adminToken(OWNER); }

    private String newSet() {
        return given().contentType("application/json")
            .header("Authorization", "Bearer " + token())
            .body("{\"secrets\":{\"user\":\"svc_a\",\"password\":\"passA\"}}")
            .when().post("/api/owners/" + OWNER + "/secret-sets")
            .then().statusCode(200)
            .extract().path("id");
    }

    @Test @Order(1)
    void createSet() {
        given().contentType("application/json")
            .header("Authorization", "Bearer " + token())
            .body("{\"secrets\":{\"user\":\"svc_a\",\"password\":\"passA\"}}")
            .when().post("/api/owners/" + OWNER + "/secret-sets")
            .then().statusCode(200)
            .body("name", equalTo("default"));
    }

    @Test @Order(2)
    void createSetWithName() {
        given().contentType("application/json")
            .header("Authorization", "Bearer " + token())
            .queryParam("name", "db-prod")
            .body("{\"secrets\":{\"user\":\"svc_a\",\"password\":\"passA\"}}")
            .when().post("/api/owners/" + OWNER + "/secret-sets")
            .then().statusCode(200)
            .body("name", equalTo("db-prod"));
    }

    @Test @Order(3)
    void createBulk() {
        given().header("Authorization", "Bearer " + token())
            .contentType("application/json")
            .body("{\"db-prod\":{\"password\":\"p1\"},\"stripe\":{\"api-key\":\"k1\"}}")
            .when().post("/api/owners/" + OWNER + "/secret-sets/bulk")
            .then().statusCode(200)
            .body("size()", equalTo(2));
    }

    @Test @Order(4)
    void listSets() {
        newSet();
        given().header("Authorization", "Bearer " + token())
            .when().get("/api/owners/" + OWNER + "/secret-sets")
            .then().statusCode(200)
            .body("items.size()", equalTo(1));
    }

    @Test @Order(5)
    void countSets() {
        newSet();
        given().header("Authorization", "Bearer " + token())
            .when().get("/api/owners/" + OWNER + "/secret-sets/count")
            .then().statusCode(200)
            .body("count", equalTo(1));
    }

    @Test @Order(6)
    void getById() {
        String id = newSet();
        given().header("Authorization", "Bearer " + token())
            .when().get("/api/owners/" + OWNER + "/secret-sets/" + id)
            .then().statusCode(200)
            .body("password", equalTo("passA"));
    }

    @Test @Order(7)
    void getEntry() {
        String id = newSet();
        given().header("Authorization", "Bearer " + token())
            .when().get("/api/owners/" + OWNER + "/secret-sets/" + id + "/entries/password")
            .then().statusCode(200)
            .body("password", equalTo("passA"));
    }

    @Test @Order(8)
    void putById() {
        String id = newSet();
        given().header("Authorization", "Bearer " + token())
            .contentType("application/json")
            .body("{\"secrets\":{\"user\":\"svc_a\",\"password\":\"newPass\"}}")
            .when().put("/api/owners/" + OWNER + "/secret-sets/" + id)
            .then().statusCode(200)
            .body("status", equalTo("saved"));
    }

    @Test @Order(9)
    void putEntry() {
        String id = newSet();
        given().header("Authorization", "Bearer " + token())
            .contentType("application/json")
            .body("{\"value\":\"v\"}")
            .when().put("/api/owners/" + OWNER + "/secret-sets/" + id + "/entries/toto")
            .then().statusCode(200)
            .body("status", equalTo("saved"));
    }

    @Test @Order(10)
    void deleteEntry() {
        String id = newSet();
        given().header("Authorization", "Bearer " + token())
            .when().delete("/api/owners/" + OWNER + "/secret-sets/" + id + "/entries/password")
            .then().statusCode(200)
            .body("status", equalTo("deleted"));
    }

    @Test @Order(11)
    void deleteSet() {
        String id = newSet();
        given().header("Authorization", "Bearer " + token())
            .when().delete("/api/owners/" + OWNER + "/secret-sets/" + id)
            .then().statusCode(200)
            .body("status", equalTo("deleted"));
    }

    @Test @Order(12)
    void deleteAllSets() {
        newSet();
        given().header("Authorization", "Bearer " + token())
            .when().delete("/api/owners/" + OWNER + "/secret-sets?confirm=DELETE_ALL")
            .then().statusCode(200)
            .body("status", equalTo("all_deleted"));
    }

    @Test @Order(13)
    void rotationStatusOwner() {
        newSet();
        given().header("Authorization", "Bearer " + token())
            .when().get("/api/owners/" + OWNER + "/secret-sets/rotation/status")
            .then().statusCode(200);
    }

    @Test @Order(14)
    void rotateOwner() {
        newSet();
        given().header("Authorization", "Bearer " + token())
            .when().post("/api/owners/" + OWNER + "/secret-sets/rotation")
            .then().statusCode(200);
    }

    @Test @Order(15)
    void ownerAudit() {
        newSet();
        given().header("Authorization", "Bearer " + token())
            .when().get("/api/owners/" + OWNER + "/audit")
            .then().statusCode(200)
            .body("items.size()", greaterThan(0));
    }

    @Test @Order(16)
    void adminAudit() {
        newSet();
        given().header("Authorization", "Bearer " + adminToken())
            .when().get("/api/admin/audit")
            .then().statusCode(200);
    }

    @Test @Order(17)
    void adminRotationStatus() {
        given().header("Authorization", "Bearer " + adminToken())
            .when().get("/api/admin/rotation")
            .then().statusCode(200);
    }

    @Test @Order(18)
    void adminRotate() {
        newSet();
        given().header("Authorization", "Bearer " + adminToken())
            .when().post("/api/admin/rotation")
            .then().statusCode(200);
    }

    @Test @Order(19)
    void pagination() {
        for (int i = 0; i < 5; i++) newSet();
        given().header("Authorization", "Bearer " + token())
            .queryParam("page", 0).queryParam("size", 2)
            .when().get("/api/owners/" + OWNER + "/secret-sets")
            .then().statusCode(200)
            .body("items.size()", equalTo(2));
    }

    @Test @Order(20)
    void nameFilter() {
        given().header("Authorization", "Bearer " + token())
            .contentType("application/json")
            .queryParam("name", "filtered")
            .body("{\"secrets\":{\"k\":\"v\"}}")
            .when().post("/api/owners/" + OWNER + "/secret-sets")
            .then().statusCode(200);
        given().header("Authorization", "Bearer " + token())
            .queryParam("name", "filtered")
            .when().get("/api/owners/" + OWNER + "/secret-sets")
            .then().statusCode(200)
            .body("items.size()", equalTo(1));
    }

    @Test @Order(21)
    void sortValid() {
        newSet();
        given().header("Authorization", "Bearer " + token())
            .queryParam("sort", "name,asc")
            .when().get("/api/owners/" + OWNER + "/secret-sets")
            .then().statusCode(200);
    }
}
