package io.browserservice.api.controller;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.browserservice.api.error.UpstreamUnavailableException;
import io.browserservice.api.testsupport.TestTokens;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.Dimension;
import org.openqa.selenium.Point;

/** {@code /v1/sessions} and {@code /v1/sessions/{id}} over HTTP. */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(AbstractHttpTest.Profile.class)
class SessionsHttpTest extends AbstractHttpTest {

  private String owner() {
    return TestTokens.DEFAULT_TENANT + ":" + subject;
  }

  @Test
  void createReturns201() {
    json("{\"browser_type\":\"CHROME\"}")
        .post("/v1/sessions")
        .then()
        .statusCode(201)
        .body("session_id", notNullValue())
        .body("owner_id", equalTo(owner()))
        .body("browser_type", equalTo("CHROME"))
        .body("expires_at", notNullValue());
  }

  @Test
  void createWithoutBrowserTypeIs400() {
    json("{}")
        .post("/v1/sessions")
        .then()
        .statusCode(400)
        .body("error.code", equalTo("validation_failed"));
  }

  @Test
  void createWithUnparseableJsonIs400() {
    json("{")
        .post("/v1/sessions")
        .then()
        .statusCode(400)
        .body("error.code", equalTo("validation_failed"));
  }

  @Test
  void createBeyondCapIs429() {
    for (int i = 0; i < 3; i++) {
      createSession("CHROME");
    }
    json("{\"browser_type\":\"CHROME\"}")
        .post("/v1/sessions")
        .then()
        .statusCode(429)
        .body("error.code", equalTo("session_cap_exceeded"));
  }

  @Test
  void createWhenHubIsDownIs502() {
    org.mockito.Mockito.doThrow(new UpstreamUnavailableException("down"))
        .when(drivers)
        .create(any());
    json("{\"browser_type\":\"CHROME\"}")
        .post("/v1/sessions")
        .then()
        .statusCode(502)
        .body("error.code", equalTo("upstream_unavailable"));
  }

  @Test
  void listShowsOnlyTheCallersSessions() {
    String id = createSession("CHROME");

    authed().get("/v1/sessions").then().statusCode(200).body("sessions.session_id", contains(id));
    authedAs("other-" + subject)
        .get("/v1/sessions")
        .then()
        .statusCode(200)
        .body("sessions", empty());
  }

  @Test
  void listWithoutTokenIs401() {
    given().get("/v1/sessions").then().statusCode(401);
  }

  @Test
  void describeReturnsState() {
    when(driver.getCurrentUrl()).thenReturn("https://example.com/");
    when(driver.manage().window().getSize()).thenReturn(new Dimension(1000, 800));
    when(browser.getViewportScrollOffset()).thenReturn(new Point(0, 25));
    String id = createSession("CHROME");

    authed()
        .get("/v1/sessions/" + id)
        .then()
        .statusCode(200)
        .body("owner_id", equalTo(owner()))
        .body("current_url", equalTo("https://example.com/"))
        .body("viewport.width", equalTo(1000))
        .body("scroll_offset.y", equalTo(25))
        .body("last_used_at", notNullValue())
        .body("idle_ttl_seconds", equalTo(300))
        .body("absolute_ttl_seconds", equalTo(1800));
  }

  @Test
  void describeUnknownSessionIs404WithRequestId() {
    authed()
        .header("X-Request-Id", "trace-1")
        .get("/v1/sessions/" + UUID.randomUUID())
        .then()
        .statusCode(404)
        .header("X-Request-Id", "trace-1")
        .body("error.code", equalTo("session_not_found"))
        .body("error.request_id", equalTo("trace-1"));
  }

  @Test
  void describeSomeoneElsesSessionIs403() {
    String id = createSession("CHROME");

    authedAs("other-" + subject)
        .get("/v1/sessions/" + id)
        .then()
        .statusCode(403)
        .body("error.code", equalTo("session_forbidden"))
        .body("error.details.session_id", equalTo(id));
  }

  @Test
  void deleteReturns204AndClosesTheDriver() {
    String id = createSession("CHROME");

    authed().delete("/v1/sessions/" + id).then().statusCode(204);

    verify(browser).close();
    authed().get("/v1/sessions/" + id).then().statusCode(404);
  }

  /** JAX-RS treats a path parameter that does not convert as an unmatched route. */
  @Test
  void deleteWithInvalidUuidIs404() {
    authed()
        .delete("/v1/sessions/not-a-uuid")
        .then()
        .statusCode(404)
        .body("error.code", equalTo("route_not_found"));
  }
}
