package io.browserservice.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.looksee.browser.Browser;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.SessionStore;
import io.browserservice.api.session.TestSessions;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.smallrye.faulttolerance.api.CircuitBreakerMaintenance;
import io.smallrye.faulttolerance.api.CircuitBreakerState;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.UUID;
import org.eclipse.microprofile.faulttolerance.exceptions.CircuitBreakerOpenException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.remote.UnreachableBrowserException;

/** Calls the CDI-managed {@link AlertService} so the guard's interceptors really fire. */
@QuarkusTest
@TestProfile(SeleniumGuardTest.NoDbProfile.class)
class AlertServiceFaultToleranceTest {

  @Inject SessionStore store;

  private static final CallerId ALICE = CallerId.of("test-tenant", "alice");

  @Inject AlertService service;

  @Inject SessionRegistry registry;

  @Inject CircuitBreakerMaintenance maintenance;

  private UUID sessionId;

  @BeforeEach
  void resetBreaker() {
    maintenance.resetAll();
  }

  @AfterEach
  void cleanUp() {
    registry.remove(sessionId);
    maintenance.resetAll();
  }

  @Test
  void transportFailuresOpenTheSharedBreakerAndStopFurtherDriverCalls() {
    Browser browser = mock(Browser.class);
    WebDriver driver = mock(WebDriver.class);
    when(browser.getDriver()).thenReturn(driver);
    when(driver.switchTo()).thenThrow(new UnreachableBrowserException("down"));
    sessionId = register(browser);

    for (int i = 0; i < 20; i++) {
      assertThatThrownBy(() -> service.getAlert(sessionId, ALICE))
          .isInstanceOf(UnreachableBrowserException.class);
    }

    assertThat(maintenance.currentState("selenium")).isEqualTo(CircuitBreakerState.OPEN);
    assertThatThrownBy(() -> service.getAlert(sessionId, ALICE))
        .isInstanceOf(CircuitBreakerOpenException.class);
    verify(driver, org.mockito.Mockito.times(20)).switchTo();
    verify(browser, never()).getSource();
  }

  private UUID register(Browser browser) {
    SessionHandle handle =
        TestSessions.desktop(
            store,
            browser,
            ALICE,
            BrowserType.CHROME,
            Duration.ofSeconds(60),
            Duration.ofSeconds(120));
    registry.acquirePermit();
    registry.register(handle);
    return handle.id();
  }
}
