package com.dbsealedsets.secrets;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.extension.ExtendWith;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThan;

@ExtendWith(DbResetExtension.class)
@QuarkusTest
public class AdminGlobalAccessTest {
    private UUID admin;
    private UUID otherUser;

    @Inject OwnerRepository owners;

    @BeforeEach
    void freshIds() {
        admin = UuidV7.generate();
        otherUser = UuidV7.generate();
    }

    @BeforeEach
    @AfterEach
    @Transactional
    void resetOwners() {
        owners.deleteAll();
    }

    private String adminToken() {
        return TestJwtUtil.adminToken(admin);
    }

    @Test
    void adminCanCrudSetForThirdPartyOwnerAndAuditRecordsActorTarget() {
        String ownerId = given().header("Authorization", "Bearer " + adminToken())
                .contentType("application/json")
                .when().post("/api/admin/owners")
                .then().statusCode(201)
                .extract().path("ownerId");
        String base = "/api/owners/" + ownerId + "/secret-sets";

        String setId = given().header("Authorization", "Bearer " + adminToken())
                .contentType("application/json")
                .queryParam("name", "third-party")
                .body("{\"secrets\":{\"k\":\"v\"}}")
                .when().post(base)
                .then().statusCode(200)
                .extract().path("id");

        given().header("Authorization", "Bearer " + adminToken())
                .when().get(base + "/" + setId)
                .then().statusCode(200)
                .body("k", equalTo("v"));

        given().header("Authorization", "Bearer " + adminToken())
                .contentType("application/json")
                .body("{\"secrets\":{\"k\":\"v2\"}}")
                .when().put(base + "/" + setId)
                .then().statusCode(200);
        given().header("Authorization", "Bearer " + adminToken())
                .when().get(base + "/" + setId)
                .then().statusCode(200)
                .body("k", equalTo("v2"));

        given().header("Authorization", "Bearer " + adminToken())
                .when().delete(base + "/" + setId)
                .then().statusCode(200);

        for (String action : List.of("CREATE_SET", "UPDATE_SET", "DELETE_SET")) {
            given().header("Authorization", "Bearer " + adminToken())
                    .queryParam("owner", ownerId)
                    .queryParam("action", action)
                    .when().get("/api/admin/audit")
                    .then().statusCode(200)
                    .body("items.size()", greaterThan(0))
                    .body("items[0].action", equalTo(action))
                    .body("items[0].actorOwnerId", equalTo(admin.toString()))
                    .body("items[0].targetOwnerId", equalTo(ownerId));
        }
    }

    @Test
    void userCannotAccessAnotherOwner() {
        UUID victim = UuidV7.generate();
        String userToken = TestJwtUtil.tokenFor(otherUser);

        given().header("Authorization", "Bearer " + userToken)
                .when().get("/api/owners/" + victim + "/secret-sets")
                .then().statusCode(403);
        given().header("Authorization", "Bearer " + userToken)
                .contentType("application/json")
                .body("{\"secrets\":{\"k\":\"v\"}}")
                .when().post("/api/owners/" + victim + "/secret-sets")
                .then().statusCode(403);
    }
}
