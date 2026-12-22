package io.browserservice.api.audit;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.looksee.browser.Browser;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.testsupport.TestTokens;
import io.browserservice.api.web.JwtAuthIT;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import org.jboss.logmanager.LogContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.WebDriver;

/** Drives real requests through the interceptors and reads the audit log lines back. */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(JwtAuthIT.AuthTestProfile.class)
class SessionAuditTrailTest {

  private static final CallerId ALICE = CallerId.of("test-tenant", "alice");
  private static final String PAGE = "http://93.184.216.34/account?token=s3cret";

  @Inject SessionRegistry registry;

  private final List<String> lines = new CopyOnWriteArrayList<>();
  private final Handler capture =
      new Handler() {
        @Override
        public void publish(LogRecord record) {
          lines.add(record.getMessage());
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
      };

  @BeforeEach
  void listen() {
    LogContext.getLogContext().getLogger(SessionAudit.LOGGER).addHandler(capture);
  }

  @AfterEach
  void stopListening() {
    LogContext.getLogContext().getLogger(SessionAudit.LOGGER).removeHandler(capture);
  }

  @Test
  void recordsSessionLifecycle() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    when(driver.getCurrentUrl()).thenReturn(PAGE);
    SessionHandle handle =
        SessionHandle.desktop(
            browser, ALICE, BrowserType.CHROME, Duration.ofMinutes(5), Duration.ofMinutes(30));
    registry.acquirePermit();
    registry.register(handle);
    String session = "/v1/sessions/" + handle.id();

    post("alice", session + "/navigate", "{\"url\":\"" + PAGE + "\"}", 200);
    post("alice", session + "/navigate", "{\"url\":\"http://169.254.169.254/latest\"}", 400);
    post("mallory", session + "/navigate", "{\"url\":\"http://93.184.216.35/evil\"}", 403);
    post("alice", session + "/dom/remove", "{\"preset\":\"GDPR\"}", 204);
    given()
        .header("Authorization", "Bearer " + TestTokens.mint("alice"))
        .header("X-Forwarded-For", "6.6.6.6, 203.0.113.9")
        .header("X-Request-Id", "req-close")
        .delete(session)
        .then()
        .statusCode(204);

    List<JsonNode> events = events(handle.id().toString());
    assertThat(events)
        .extracting(e -> e.get("event_type").asText() + " " + e.get("outcome").asText())
        .containsExactly(
            "CREATE SUCCESS",
            "NAVIGATE SUCCESS",
            "NAVIGATE BLOCKED",
            "NAVIGATE DENIED",
            "DOM_ACTION SUCCESS",
            "CLOSE SUCCESS");

    JsonNode navigate = events.get(1);
    assertThat(navigate.get("log_type").asText()).isEqualTo("session_audit");
    assertThat(navigate.get("caller_id").asText()).isEqualTo(ALICE.value());
    assertThat(navigate.get("jti").asText()).isNotBlank();
    assertThat(navigate.get("client_ip").asText()).isEqualTo("203.0.113.9");
    assertThat(navigate.get("target_url").asText())
        .isEqualTo("http://93.184.216.34/account?token=***");
    assertThat(navigate.get("request_id").asText()).isNotBlank();
    assertThat(events.get(2).get("reason").asText()).isEqualTo("METADATA");
    assertThat(events.get(3).get("caller_id").asText()).isEqualTo("test-tenant:mallory");

    // Neither the blocked URL nor another caller's replaces the one the owner loaded.
    assertThat(events.get(4).get("target_url").asText())
        .isEqualTo(navigate.get("target_url").asText());

    JsonNode close = events.get(5);
    assertThat(close.get("action").asText()).isEqualTo("session.close");
    assertThat(close.get("request_id").asText()).isEqualTo("req-close");
    assertThat(close.get("client_ip").asText()).isEqualTo("203.0.113.9");
    assertThat(close.get("target_url").asText()).isEqualTo(navigate.get("target_url").asText());
  }

  private static void post(String subject, String path, String body, int status) {
    given()
        .header("Authorization", "Bearer " + TestTokens.mint(subject))
        .header("X-Forwarded-For", "6.6.6.6, 203.0.113.9")
        .contentType("application/json")
        .body(body)
        .post(path)
        .then()
        .statusCode(status);
  }

  private List<JsonNode> events(String sessionId) {
    ObjectMapper mapper = new ObjectMapper();
    List<JsonNode> events = new ArrayList<>();
    for (String line : lines) {
      try {
        JsonNode event = mapper.readTree(line);
        if (sessionId.equals(event.path("session_id").asText())) {
          events.add(event);
        }
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
    return events;
  }
}
