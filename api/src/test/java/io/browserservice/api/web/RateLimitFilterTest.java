package io.browserservice.api.web;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;

import io.browserservice.api.testsupport.TestTokens;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(RateLimitFilterTest.LowLimitProfile.class)
class RateLimitFilterTest {

  @Test
  void exhaustedCallerGets429WhileOthersProceed() {
    String token = TestTokens.mint("greedy");
    for (int i = 0; i < 2; i++) {
      given().header("Authorization", "Bearer " + token).get("/v1/sessions").then().statusCode(200);
    }
    given()
        .header("Authorization", "Bearer " + token)
        .when()
        .get("/v1/sessions")
        .then()
        .statusCode(429)
        .header("Retry-After", equalTo("60"))
        .body("error.code", equalTo("rate_limited"));
    // 429 comes before the 400 of a bad body, and 401 before 429.
    given()
        .header("Authorization", "Bearer " + token)
        .contentType("application/json")
        .body("not json")
        .post("/v1/sessions")
        .then()
        .statusCode(429);
    given().get("/v1/sessions").then().statusCode(401);
    given()
        .header("Authorization", "Bearer " + TestTokens.mint("patient"))
        .get("/v1/sessions")
        .then()
        .statusCode(200);
  }

  public static class LowLimitProfile extends JwtAuthIT.AuthTestProfile {
    @Override
    public Map<String, String> getConfigOverrides() {
      Map<String, String> overrides = new HashMap<>(super.getConfigOverrides());
      overrides.put("browserservice.rate-limit.requests-per-minute", "1");
      overrides.put("browserservice.rate-limit.burst", "2");
      return overrides;
    }
  }
}
