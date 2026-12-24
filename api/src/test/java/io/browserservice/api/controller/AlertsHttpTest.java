package io.browserservice.api.controller;

import static org.hamcrest.Matchers.equalTo;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.Alert;
import org.openqa.selenium.NoAlertPresentException;

/** Alert detection and response endpoints over HTTP. */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(AbstractHttpTest.Profile.class)
class AlertsHttpTest extends AbstractHttpTest {

  private String session() {
    return "/v1/sessions/" + createSession("CHROME");
  }

  private Alert alert() {
    Alert alert = mock(Alert.class);
    when(alert.getText()).thenReturn("hi");
    when(driver.switchTo().alert()).thenReturn(alert);
    return alert;
  }

  @Test
  void getAlertReturnsText() {
    alert();
    authed()
        .get(session() + "/alert")
        .then()
        .statusCode(200)
        .body("present", equalTo(true))
        .body("text", equalTo("hi"));
  }

  @Test
  void getAlertReportsAbsence() {
    when(driver.switchTo().alert()).thenThrow(new NoAlertPresentException());
    authed().get(session() + "/alert").then().statusCode(200).body("present", equalTo(false));
  }

  @Test
  void getAlertOfUnknownSessionIs404() {
    authed()
        .get("/v1/sessions/" + UUID.randomUUID() + "/alert")
        .then()
        .statusCode(404)
        .body("error.code", equalTo("session_not_found"));
  }

  @Test
  void respondReturns204AndAcceptsTheAlert() {
    Alert alert = alert();
    json("{\"choice\":\"accept\"}").post(session() + "/alert/respond").then().statusCode(204);
    verify(alert).accept();
  }

  @Test
  void respondWithoutChoiceIs400() {
    json("{}")
        .post(session() + "/alert/respond")
        .then()
        .statusCode(400)
        .body("error.code", equalTo("validation_failed"));
  }
}
