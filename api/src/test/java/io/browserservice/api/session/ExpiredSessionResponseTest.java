package io.browserservice.api.session;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;
import static org.mockito.Mockito.mock;

import com.looksee.browser.Browser;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.error.SessionExpiredException;
import io.browserservice.api.error.SessionNotFoundException;
import io.browserservice.api.testsupport.TestTokens;
import io.browserservice.api.web.JwtAuthIT;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What callers are told about a session that expired. */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(JwtAuthIT.AuthTestProfile.class)
class ExpiredSessionResponseTest {

  private static final CallerId ALICE = CallerId.of("test-tenant", "alice");

  @Inject SessionRegistry registry;

  @Inject SessionLifecycle lifecycle;

  @Inject SessionStore store;

  private UUID expiredSession() {
    SessionRecord record =
        SessionRecord.open(
            ALICE, BrowserType.CHROME, Duration.ofMinutes(5), Duration.ofMinutes(30));
    registry.acquirePermit();
    lifecycle.open(
        record,
        new SessionHandle(record.id(), DriverFactory.StartedDriver.unleased(mock(Browser.class))));
    lifecycle.expire(record.id(), Instant.now().plus(Duration.ofMinutes(10)), false);
    return record.id();
  }

  @Test
  void ownerIsToldTheSessionExpired() {
    UUID id = expiredSession();

    for (String method : new String[] {"GET", "DELETE"}) {
      given()
          .header("Authorization", "Bearer " + TestTokens.mint("alice"))
          .request(method, "/v1/sessions/" + id)
          .then()
          .statusCode(410)
          .body("error.code", equalTo("session_expired"))
          .body("error.details.session_id", equalTo(id.toString()))
          .body("error.details.reason", equalTo("idle"));
    }
  }

  @Test
  void anyoneElseIsAnsweredAsForAnUnknownId() {
    UUID id = expiredSession();

    given()
        .header("Authorization", "Bearer " + TestTokens.mint("mallory"))
        .get("/v1/sessions/" + id)
        .then()
        .statusCode(404)
        .body("error.code", equalTo("session_not_found"));
  }

  @Test
  void sessionThatExpiredAfterTheOwnerCheckIsStillReportedExpired() {
    UUID id = expiredSession();

    assertThat(GoneSessions.error(store, id)).isInstanceOf(SessionExpiredException.class);
    assertThatThrownBy(
            () -> {
              throw GoneSessions.error(store, UUID.randomUUID());
            })
        .isInstanceOf(SessionNotFoundException.class);
  }
}
