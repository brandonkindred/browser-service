package io.browserservice.api.controller;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.mockito.Mockito.when;

import io.browserservice.api.dto.HubStatus;
import io.browserservice.api.dto.ReadinessResponse;
import io.browserservice.api.service.ReadinessService;
import io.quarkus.test.InjectMock;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.junit.mockito.MockitoConfig;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Liveness and readiness probes over HTTP. Both are public. */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(AbstractHttpTest.Profile.class)
class OpsHttpTest extends AbstractHttpTest {

  /** Mocked so the result does not depend on what listens on the configured hub port. */
  @InjectMock
  @MockitoConfig(convertScopes = true)
  ReadinessService readiness;

  private void probeReturns(String status, boolean reachable) {
    when(readiness.probe())
        .thenReturn(
            new ReadinessResponse(
                status, List.of(new HubStatus("http://x/wd/hub", reachable)), List.of()));
  }

  @Test
  void healthzReturnsOkAndRequestId() {
    given()
        .get("/healthz")
        .then()
        .statusCode(200)
        .header("X-Request-Id", notNullValue())
        .body("status", equalTo("ok"));
  }

  @Test
  void healthzEchoesTheIncomingRequestId() {
    given()
        .header("X-Request-Id", "abc-123")
        .get("/healthz")
        .then()
        .header("X-Request-Id", "abc-123");
  }

  @Test
  void healthzRejectsPost() {
    given()
        .post("/healthz")
        .then()
        .statusCode(405)
        .body("error.code", equalTo("method_not_allowed"));
  }

  @Test
  void readyzReturns200WhenReady() {
    probeReturns("ready", true);
    given().get("/readyz").then().statusCode(200).body("status", equalTo("ready"));
  }

  @Test
  void readyzReturns503WhenDegraded() {
    probeReturns("degraded", false);
    given().get("/readyz").then().statusCode(503).body("status", equalTo("degraded"));
  }
}
