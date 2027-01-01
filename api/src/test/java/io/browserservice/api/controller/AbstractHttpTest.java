package io.browserservice.api.controller;

import static io.restassured.RestAssured.given;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import com.looksee.browser.Browser;
import com.looksee.browser.MobileDevice;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.session.DriverFactory;
import io.browserservice.api.session.SessionEnded;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionLifecycle;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.testsupport.MockScreenshots;
import io.browserservice.api.testsupport.TestTokens;
import io.browserservice.api.web.JwtAuthIT;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.mockito.MockitoConfig;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import io.smallrye.faulttolerance.api.CircuitBreakerMaintenance;
import jakarta.inject.Inject;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebDriver;

/**
 * Set-up shared by the controller tests: real HTTP, real bearer tokens and real services, with only
 * the {@link DriverFactory} replaced so no Selenium grid is needed.
 */
abstract class AbstractHttpTest {

  @InjectMock
  @MockitoConfig(convertScopes = true)
  DriverFactory drivers;

  @Inject SessionRegistry registry;
  @Inject SessionLifecycle lifecycle;
  @Inject CircuitBreakerMaintenance breakers;

  Browser browser;
  MobileDevice device;
  WebDriver driver;
  String subject;

  @BeforeEach
  void stubDrivers() {
    breakers.resetAll();
    // A fresh caller per test keeps rate-limit buckets and session lists apart.
    subject = "user-" + UUID.randomUUID();
    driver =
        mock(
            WebDriver.class,
            withSettings()
                .extraInterfaces(JavascriptExecutor.class)
                .defaultAnswer(org.mockito.Mockito.RETURNS_DEEP_STUBS));
    browser = mock(Browser.class);
    MockScreenshots.dispatch(browser);
    device = mock(MobileDevice.class);
    MockScreenshots.dispatch(device);
    when(browser.getDriver()).thenReturn(driver);
    when(device.getDriver()).thenReturn(driver);
    when(drivers.create(any()))
        .thenAnswer(
            call ->
                DriverFactory.StartedDriver.unleased(
                    call.<BrowserType>getArgument(0).isMobile() ? device : browser));
  }

  @AfterEach
  void closeSessions() {
    registry.snapshot().stream()
        .map(SessionHandle::id)
        .forEach(id -> lifecycle.close(id, SessionEnded.Reason.CLIENT_CLOSED));
  }

  /** A request authenticated as this test's caller. */
  RequestSpecification authed() {
    return authedAs(subject);
  }

  static RequestSpecification authedAs(String who) {
    return given().header("Authorization", "Bearer " + TestTokens.mint(who));
  }

  RequestSpecification json(String body) {
    return authed().contentType(ContentType.JSON).body(body);
  }

  String createSession(String browserType) {
    return json("{\"browser_type\":\"" + browserType + "\"}")
        .post("/v1/sessions")
        .then()
        .statusCode(201)
        .extract()
        .path("session_id");
  }

  public static class Profile extends JwtAuthIT.AuthTestProfile {
    @Override
    public Map<String, String> getConfigOverrides() {
      Map<String, String> overrides = new HashMap<>(super.getConfigOverrides());
      overrides.put("browserservice.session.max-concurrent", "3");
      // One replica with room for all three, or the pool would hold the limit to 1.
      overrides.put("browserservice.selenium.replica-capacity", "3");
      overrides.put("browserservice.session.lock-acquire-timeout-ms", "500");
      return overrides;
    }
  }
}
