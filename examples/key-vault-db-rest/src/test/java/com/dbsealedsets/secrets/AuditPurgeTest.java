package com.dbsealedsets.secrets;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.extension.ExtendWith;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.startsWith;

@ExtendWith(DbResetExtension.class)
@QuarkusTest
public class AuditPurgeTest {
    private static final String PURGE = "/api/admin/audit";

    @Inject SecretSetService svc;

    private UUID admin;
    private UUID owner;

    @BeforeEach
    void freshIds() {
        admin = UuidV7.generate();
        owner = UuidV7.generate();
    }

    @AfterEach
    void cleanup() {
        try { svc.deleteAllSets(owner); } catch (Exception ignored) {}
    }

    private String adminToken() { return TestJwtUtil.adminToken(admin); }

    /** Produces a real audit row (CREATE_SET) through the public API. */
    private void createAuditRow() {
        given().contentType("application/json")
            .header("Authorization", "Bearer " + TestJwtUtil.tokenFor(owner))
            .body("{\"secrets\":{\"k\":\"v\"}}")
            .when().post("/api/owners/" + owner + "/secret-sets")
            .then().statusCode(200);
    }

    @Test
    void purgeDeletesOlderAuditsAndRecordsAuditPurged() {
        createAuditRow();
        String before = Instant.now().plus(1, ChronoUnit.HOURS).toString();

        given().header("Authorization", "Bearer " + adminToken())
            .queryParam("before", before)
            .queryParam("confirm", "PURGE_AUDIT")
            .when().delete(PURGE)
            .then().statusCode(200)
            .body("deleted", greaterThan(0));

        // The purge event itself is written after the delete, so it survives the purge.
        given().header("Authorization", "Bearer " + adminToken())
            .queryParam("action", "AUDIT_PURGED")
            .when().get(PURGE)
            .then().statusCode(200)
            .body("items.size()", greaterThan(0))
            .body("items[0].action", equalTo("AUDIT_PURGED"))
            .body("items[0].actorOwnerId", equalTo(admin.toString()))
            .body("items[0].targetOwnerId", equalTo(AuditActorContext.ZERO.toString()))
            .body("items[0].detail", startsWith("deleted="));
    }

    @Test
    void purgeWithPastCutoffDeletesNothingButStillAudits() {
        createAuditRow();

        given().header("Authorization", "Bearer " + adminToken())
            .queryParam("before", Instant.EPOCH.toString())
            .queryParam("confirm", "PURGE_AUDIT")
            .when().delete(PURGE)
            .then().statusCode(200)
            .body("deleted", equalTo(0));

        given().header("Authorization", "Bearer " + adminToken())
            .queryParam("action", "AUDIT_PURGED")
            .when().get(PURGE)
            .then().statusCode(200)
            .body("items.size()", greaterThan(0))
            .body("items[0].detail", equalTo("deleted=0,trigger=manual"));
    }

    @Test
    void missingBeforeIsRejected() {
        given().header("Authorization", "Bearer " + adminToken())
            .queryParam("confirm", "PURGE_AUDIT")
            .when().delete(PURGE)
            .then().statusCode(400);
    }

    @Test
    void invalidConfirmationIsRejected() {
        given().header("Authorization", "Bearer " + adminToken())
            .queryParam("before", Instant.now().toString())
            .queryParam("confirm", "NOPE")
            .when().delete(PURGE)
            .then().statusCode(400);
    }

    @Test
    void malformedBeforeIsRejected() {
        given().header("Authorization", "Bearer " + adminToken())
            .queryParam("before", "not-an-instant")
            .queryParam("confirm", "PURGE_AUDIT")
            .when().delete(PURGE)
            .then().statusCode(400);
    }

    @Test
    void nonAdminUserCannotPurge() {
        given().header("Authorization", "Bearer " + TestJwtUtil.tokenFor(owner))
            .queryParam("before", Instant.now().toString())
            .queryParam("confirm", "PURGE_AUDIT")
            .when().delete(PURGE)
            .then().statusCode(403);
    }

    @Test
    void normalOwnerCannotPurge() {
        // Even a valid owner token cannot reach the admin audit surface.
        given().header("Authorization", "Bearer " + TestJwtUtil.tokenFor(owner))
            .when().get(PURGE)
            .then().statusCode(403);

        given().header("Authorization", "Bearer " + TestJwtUtil.tokenFor(owner))
            .queryParam("before", Instant.now().toString())
            .queryParam("confirm", "PURGE_AUDIT")
            .when().delete(PURGE)
            .then().statusCode(403);
    }
}
