package io.browserservice.api.session;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;

import io.browserservice.api.web.JwtAuthIT;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import org.junit.jupiter.api.Test;

@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(JwtAuthIT.AuthTestProfile.class)
class GridPoolMetricsTest {

  // Nothing injects the pool yet, so this also shows that it is created at startup.
  @Test
  void leasesInUseAreScrapedPerReplica() {
    given()
        .when()
        .get("/metrics")
        .then()
        .statusCode(200)
        .body(containsString("bs_grid_leases_in_use{"))
        .body(containsString("replica=\"http://localhost:4444/wd/hub\""));
  }
}
