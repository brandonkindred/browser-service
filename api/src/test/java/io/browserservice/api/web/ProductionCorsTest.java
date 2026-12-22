package io.browserservice.api.web;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Exercises the {@code %prod} CORS block of {@code application.yaml}. */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(ProductionCorsTest.ProdProfile.class)
class ProductionCorsTest {

  private static final String ALLOWED = "https://app.example.com";

  @Test
  void unlistedOriginGetsNoAllowOriginHeader() {
    given()
        .header("Origin", "https://evil.com")
        .when()
        .get("/healthz")
        .then()
        .statusCode(403)
        .header("Access-Control-Allow-Origin", nullValue());
  }

  @Test
  void listedOriginPreflightIsAllowedWithoutToken() {
    given()
        .header("Origin", ALLOWED)
        .header("Access-Control-Request-Method", "POST")
        .header("Access-Control-Request-Headers", "Authorization")
        .when()
        .options("/v1/sessions")
        .then()
        .statusCode(200)
        .header("Access-Control-Allow-Origin", equalTo(ALLOWED));
  }

  @Test
  void openApiDocumentStaysReachable() {
    given().when().get("/v3/api-docs").then().statusCode(200);
  }

  public static class ProdProfile extends JwtAuthIT.AuthTestProfile {
    @Override
    public String getConfigProfile() {
      return "prod";
    }

    @Override
    public Map<String, String> getConfigOverrides() {
      Map<String, String> overrides = new HashMap<>(super.getConfigOverrides());
      overrides.put("CORS_ALLOWED_ORIGINS", ALLOWED);
      return overrides;
    }
  }
}
