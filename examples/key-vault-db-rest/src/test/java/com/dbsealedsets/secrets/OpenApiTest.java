package com.dbsealedsets.secrets;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.Test;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
@ExtendWith(DbResetExtension.class)
@QuarkusTest
public class OpenApiTest {
    @Test void openApiListsCrudRoutes() {
        given().when().get("/q/openapi").then().statusCode(200)
            .body(containsString("/api/owners/{ownerId}/secret-sets"))
            .body(containsString("CREATE - Insert a new encrypted secret set"));
    }
    @Test void swaggerUiServes() { given().when().get("/q/swagger-ui").then().statusCode(200); }
    @Test void openApiYamlServes() { given().when().get("/q/openapi.yaml").then().statusCode(200).body(containsString("openapi:")); }
}
