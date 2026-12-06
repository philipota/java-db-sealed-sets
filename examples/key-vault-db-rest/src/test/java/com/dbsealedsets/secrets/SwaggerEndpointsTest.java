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
public class SwaggerEndpointsTest {
    private UUID owner;

    @BeforeEach
    void freshOwner() {
        owner = UuidV7.generate();
    }

    private String token() { return TestJwtUtil.tokenFor(owner); }
    private String adminToken() { return TestJwtUtil.adminToken(owner); }

    private String newSet() {
        return given().contentType("application/json")
            .header("Authorization", "Bearer " + token())
            .body("{\"secrets\":{\"user\":\"svc_a\",\"password\":\"passA\"}}")
            .when().post("/api/owners/" + owner + "/secret-sets")
            .then().statusCode(200)
            .extract().path("id");
    }

    @Test
    void createSet() {
        given().contentType("application/json")
            .header("Authorization", "Bearer " + token())
            .body("{\"secrets\":{\"user\":\"svc_a\",\"password\":\"passA\"}}")
            .when().post("/api/owners/" + owner + "/secret-sets")
            .then().statusCode(200)
            .body("name", equalTo("default"));
    }

    @Test
    void createSetWithName() {
        given().contentType("application/json")
            .header("Authorization", "Bearer " + token())
            .queryParam("name", "db-prod")
            .body("{\"secrets\":{\"user\":\"svc_a\",\"password\":\"passA\"}}")
            .when().post("/api/owners/" + owner + "/secret-sets")
            .then().statusCode(200)
            .body("name", equalTo("db-prod"));
    }

    @Test
    void createBulk() {
        given().header("Authorization", "Bearer " + token())
            .contentType("application/json")
            .body("{\"db-prod\":{\"password\":\"p1\"},\"stripe\":{\"api-key\":\"k1\"}}")
            .when().post("/api/owners/" + owner + "/secret-sets/bulk")
            .then().statusCode(200)
            .body("size()", equalTo(2));
    }

    @Test
    void listSets() {
        newSet();
        given().header("Authorization", "Bearer " + token())
            .when().get("/api/owners/" + owner + "/secret-sets")
            .then().statusCode(200)
            .body("items.size()", equalTo(1));
    }

    @Test
    void countSets() {
        newSet();
        given().header("Authorization", "Bearer " + token())
            .when().get("/api/owners/" + owner + "/secret-sets/count")
            .then().statusCode(200)
            .body("count", equalTo(1));
    }

    @Test
    void getById() {
        String id = newSet();
        given().header("Authorization", "Bearer " + token())
            .when().get("/api/owners/" + owner + "/secret-sets/" + id)
            .then().statusCode(200)
            .body("password", equalTo("passA"));
    }

    @Test
    void getEntry() {
        String id = newSet();
        given().header("Authorization", "Bearer " + token())
            .when().get("/api/owners/" + owner + "/secret-sets/" + id + "/entries/password")
            .then().statusCode(200)
            .body("password", equalTo("passA"));
    }

    @Test
    void putById() {
        String id = newSet();
        given().header("Authorization", "Bearer " + token())
            .contentType("application/json")
            .body("{\"secrets\":{\"user\":\"svc_a\",\"password\":\"newPass\"}}")
            .when().put("/api/owners/" + owner + "/secret-sets/" + id)
            .then().statusCode(200)
            .body("status", equalTo("saved"));
    }

    @Test
    void putEntry() {
        String id = newSet();
        given().header("Authorization", "Bearer " + token())
            .contentType("application/json")
            .body("{\"value\":\"v\"}")
            .when().put("/api/owners/" + owner + "/secret-sets/" + id + "/entries/toto")
            .then().statusCode(200)
            .body("status", equalTo("saved"));
    }

    @Test
    void deleteEntry() {
        String id = newSet();
        given().header("Authorization", "Bearer " + token())
            .when().delete("/api/owners/" + owner + "/secret-sets/" + id + "/entries/password")
            .then().statusCode(200)
            .body("status", equalTo("deleted"));
    }

    @Test
    void deleteSet() {
        String id = newSet();
        given().header("Authorization", "Bearer " + token())
            .when().delete("/api/owners/" + owner + "/secret-sets/" + id)
            .then().statusCode(200)
            .body("status", equalTo("deleted"));
    }

    @Test
    void deleteAllSets() {
        newSet();
        given().header("Authorization", "Bearer " + token())
            .when().delete("/api/owners/" + owner + "/secret-sets?confirm=DELETE_ALL")
            .then().statusCode(200)
            .body("status", equalTo("all_deleted"));
    }

    @Test
    void rotationStatusOwner() {
        newSet();
        given().header("Authorization", "Bearer " + token())
            .when().get("/api/owners/" + owner + "/secret-sets/rotation/status")
            .then().statusCode(200);
    }

    @Test
    void rotateOwner() {
        newSet();
        given().header("Authorization", "Bearer " + token())
            .when().post("/api/owners/" + owner + "/secret-sets/rotation")
            .then().statusCode(200);
    }

    @Test
    void ownerAudit() {
        newSet();
        given().header("Authorization", "Bearer " + token())
            .when().get("/api/owners/" + owner + "/audit")
            .then().statusCode(200)
            .body("items.size()", greaterThan(0));
    }

    @Test
    void adminAudit() {
        newSet();
        given().header("Authorization", "Bearer " + adminToken())
            .when().get("/api/admin/audit")
            .then().statusCode(200);
    }

    @Test
    void adminRotationStatus() {
        given().header("Authorization", "Bearer " + adminToken())
            .when().get("/api/admin/rotation")
            .then().statusCode(200);
    }

    @Test
    void adminRotate() {
        newSet();
        given().header("Authorization", "Bearer " + adminToken())
            .when().post("/api/admin/rotation")
            .then().statusCode(200);
    }

    @Test
    void pagination() {
        for (int i = 0; i < 5; i++) newSet();
        given().header("Authorization", "Bearer " + token())
            .queryParam("page", 0).queryParam("size", 2)
            .when().get("/api/owners/" + owner + "/secret-sets")
            .then().statusCode(200)
            .body("items.size()", equalTo(2));
    }

    @Test
    void nameFilter() {
        given().header("Authorization", "Bearer " + token())
            .contentType("application/json")
            .queryParam("name", "filtered")
            .body("{\"secrets\":{\"k\":\"v\"}}")
            .when().post("/api/owners/" + owner + "/secret-sets")
            .then().statusCode(200);
        given().header("Authorization", "Bearer " + token())
            .queryParam("name", "filtered")
            .when().get("/api/owners/" + owner + "/secret-sets")
            .then().statusCode(200)
            .body("items.size()", equalTo(1));
    }

    @Test
    void sortValid() {
        newSet();
        given().header("Authorization", "Bearer " + token())
            .queryParam("sort", "name,asc")
            .when().get("/api/owners/" + owner + "/secret-sets")
            .then().statusCode(200);
    }
}
