package com.dbsealedsets.secrets;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.extension.ExtendWith;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ExtendWith(DbResetExtension.class)
@QuarkusTest
public class MetricsTest {

    @Inject SecretSetService svc;

    @Test
    void businessMetricsExposedOnPrometheusEndpoint() throws Exception {
        UUID owner = UuidV7.generate();
        var created = svc.createSet(owner, "metrics-test", Map.of("k", "v"));
        svc.readSetById(owner, created.id());
        svc.deleteSet(owner, created.id());

        String metrics = given()
                .when().get("/q/metrics")
                .then().statusCode(200)
                .extract().asString();

        assertTrue(metrics.contains("sealed_sets_operations_total"),
                "operation counter must be exposed by /q/metrics");
        assertTrue(metrics.contains("sealed_sets_operation_duration_seconds"),
                "operation duration timer must be exposed by /q/metrics");
    }
}
