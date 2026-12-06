package com.dbsealedsets.secrets;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;
@ExtendWith(DbResetExtension.class)
@QuarkusTest
public class SecretSetResourceTest {
    @Test void createReadUpdateDelete() {
        UUID owner = UuidV7.generate();
        String token = TestJwtUtil.tokenFor(owner);
        String id = given().contentType("application/json")
            .header("Authorization", "Bearer " + token)
            .queryParam("name", "db-prod")
            .body("{\"secrets\":{\"user\":\"svc_a\",\"password\":\"passA\"}}")
            .when().post("/api/owners/" + owner + "/secret-sets")
            .then().statusCode(200)
            .body("name", equalTo("db-prod"))
            .extract().path("id");
        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + owner + "/secret-sets/" + id)
            .then().statusCode(200)
            .body("password", equalTo("passA"));
        given().header("Authorization", "Bearer " + token)
            .contentType("application/json").body("{\"value\":\"new\"}")
            .when().put("/api/owners/" + owner + "/secret-sets/" + id + "/entries/toto")
            .then().statusCode(200);
        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + owner + "/secret-sets/" + id + "/entries/toto")
            .then().statusCode(200)
            .body("toto", equalTo("new"));
        given().header("Authorization", "Bearer " + token)
            .when().delete("/api/owners/" + owner + "/secret-sets/" + id)
            .then().statusCode(200);
        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + owner + "/secret-sets/" + id)
            .then().statusCode(404);
    }
    @Test void listAndCount() {
        UUID owner = UuidV7.generate();
        String token = TestJwtUtil.tokenFor(owner);
        given().header("Authorization", "Bearer " + token)
            .contentType("application/json").body("{\"secrets\":{\"a\":\"1\"}}")
            .when().post("/api/owners/" + owner + "/secret-sets").then().statusCode(200);
        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + owner + "/secret-sets").then().statusCode(200).body("items.size()", equalTo(1));
        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + owner + "/secret-sets/count").then().statusCode(200).body("count", equalTo(1));
    }
    @Test void bulkCreate() {
        UUID owner = UuidV7.generate();
        String token = TestJwtUtil.tokenFor(owner);
        given().header("Authorization", "Bearer " + token)
            .contentType("application/json").body("{\"db-prod\":{\"password\":\"p1\"},\"stripe\":{\"api-key\":\"k1\"}}")
            .when().post("/api/owners/" + owner + "/secret-sets/bulk")
            .then().statusCode(200).body("size()", equalTo(2));
    }
    @Test void deleteAll() {
        UUID owner = UuidV7.generate();
        String token = TestJwtUtil.tokenFor(owner);
        given().header("Authorization", "Bearer " + token)
            .contentType("application/json").body("{\"secrets\":{\"a\":\"1\"}}")
            .when().post("/api/owners/" + owner + "/secret-sets").then().statusCode(200);
        given().header("Authorization", "Bearer " + token)
            .when().delete("/api/owners/" + owner + "/secret-sets?confirm=DELETE_ALL").then().statusCode(200);
        given().header("Authorization", "Bearer " + token)
            .when().get("/api/owners/" + owner + "/secret-sets/count").then().statusCode(200).body("count", equalTo(0));
    }
}