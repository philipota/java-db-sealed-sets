package com.dbsealedsets.secrets;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.ws.rs.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.UUID;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

@QuarkusTest
public class ApiHardeningTest {
    private static final UUID OWNER = UUID.fromString("33333333-4444-5555-6666-777777777777");
    private static final String BASE = "/api/owners/" + OWNER + "/secret-sets";

    @Inject SecretSetService svc;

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
            .when().post(BASE)
            .then().statusCode(200)
            .extract().path("id");
    }

    @Test
    void deleteAllRequiresExplicitConfirmation() {
        newSet();

        given().header("Authorization", "Bearer " + token())
            .when().delete(BASE)
            .then().statusCode(400)
            .body("error", equalTo("validation"));

        given().header("Authorization", "Bearer " + token())
            .queryParam("confirm", "DELETE")
            .when().delete(BASE)
            .then().statusCode(400);

        given().header("Authorization", "Bearer " + token())
            .when().get(BASE + "/count")
            .then().statusCode(200)
            .body("count", equalTo(1));

        given().header("Authorization", "Bearer " + token())
            .queryParam("confirm", "DELETE_ALL")
            .when().delete(BASE)
            .then().statusCode(200)
            .body("status", equalTo("all_deleted"));

        given().header("Authorization", "Bearer " + token())
            .when().get(BASE + "/count")
            .then().statusCode(200)
            .body("count", equalTo(0));
    }

    @Test
    void invalidEntryKeyIsRejected() {
        String id = newSet();
        // '!' is not allowed by the service key regex (^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$).
        given().header("Authorization", "Bearer " + token())
            .when().get(BASE + "/" + id + "/entries/bad!key")
            .then().statusCode(400)
            .body("error", equalTo("validation"));

        given().header("Authorization", "Bearer " + token())
            .when().delete(BASE + "/" + id + "/entries/bad!key")
            .then().statusCode(400)
            .body("error", equalTo("validation"));
    }

    @Test
    void rotationRoutesAreNotDuplicated() {
        assertEquals(0, routes(SecretSetResource.class, "rotation"),
            "rotation endpoints must not be declared twice");
        assertEquals(2, routes(RotationResource.class, "/secret-sets/rotation"),
            "owner rotation endpoints belong to RotationResource");
    }

    private static long routes(Class<?> resource, String fragment) {
        return Arrays.stream(resource.getDeclaredMethods())
            .map(m -> m.getAnnotation(Path.class))
            .filter(p -> p != null && p.value().contains(fragment))
            .count();
    }

    @Test
    void successfulOperationIsAudited() {
        newSet();

        given().header("Authorization", "Bearer " + adminToken())
            .queryParam("owner", OWNER)
            .queryParam("action", "CREATE_SET")
            .when().get("/api/admin/audit")
            .then().statusCode(200)
            .body("items.size()", greaterThan(0))
            .body("items[0].action", equalTo("CREATE_SET"))
            .body("items[0].success", equalTo(true))
            .body("items[0].targetOwnerId", equalTo(OWNER.toString()));
    }

    @Test
    void rejectedDeleteAllIsAudited() {
        given().header("Authorization", "Bearer " + token())
            .when().delete(BASE)
            .then().statusCode(400);

        given().header("Authorization", "Bearer " + adminToken())
            .queryParam("owner", OWNER)
            .queryParam("action", "DELETE_ALL_SETS_REJECTED")
            .when().get("/api/admin/audit")
            .then().statusCode(200)
            .body("items.size()", greaterThan(0))
            .body("items[0].success", equalTo(false));
    }
}
