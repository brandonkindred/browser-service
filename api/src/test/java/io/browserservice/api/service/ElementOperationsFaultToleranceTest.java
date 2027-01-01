package io.browserservice.api.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.looksee.browser.Browser;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.dto.ElementScreenshotRequest;
import io.browserservice.api.dto.FindElementRequest;
import io.browserservice.api.dto.PngEncoding;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.SessionStore;
import io.browserservice.api.session.TestSessions;
import io.browserservice.api.testsupport.MockScreenshots;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.smallrye.faulttolerance.api.CircuitBreakerMaintenance;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.eclipse.microprofile.faulttolerance.exceptions.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.remote.UnreachableBrowserException;

/** Calls the CDI-managed {@link ElementOperationsService} so the fault-tolerance policy fires. */
@QuarkusTest
@TestProfile(SeleniumGuardTest.NoDbProfile.class)
class ElementOperationsFaultToleranceTest {

  @Inject SessionStore store;

  private static final CallerId ALICE = CallerId.of("test-tenant", "alice");

  @Inject ElementOperationsService service;

  @Inject SessionRegistry registry;

  @Inject CircuitBreakerMaintenance maintenance;

  private final List<UUID> sessions = new ArrayList<>();

  @BeforeEach
  void resetBreaker() {
    maintenance.resetAll();
  }

  @AfterEach
  void cleanUp() {
    sessions.forEach(registry::remove);
    maintenance.resetAll();
  }

  @Test
  void findRetriesUnreachableBrowser() {
    Browser browser = mock(Browser.class);
    when(browser.findElement(any())).thenThrow(new UnreachableBrowserException("down"));
    UUID id = register(browser).id();

    assertThatThrownBy(() -> service.find(id, ALICE, new FindElementRequest("//a")))
        .isInstanceOf(UnreachableBrowserException.class);
    verify(browser, times(3)).findElement(any());
  }

  @Test
  void findTimesOut() {
    Browser browser = mock(Browser.class);
    when(browser.findElement(any()))
        .thenAnswer(
            call -> {
              Thread.sleep(20_000);
              return null;
            });
    UUID id = register(browser).id();

    assertThatThrownBy(() -> service.find(id, ALICE, new FindElementRequest("//a")))
        .isInstanceOf(TimeoutException.class);
  }

  @Test
  void elementScreenshotRetriesButHasNoTimeout() throws Exception {
    Browser browser = mock(Browser.class);
    MockScreenshots.dispatch(browser);
    WebElement element = mock(WebElement.class);
    // The first attempt outlasts the 7s read timeout and must still be retried as a driver
    // failure rather than cut off.
    when(browser.getElementScreenshot(element))
        .thenAnswer(
            call -> {
              Thread.sleep(8_000);
              throw new UnreachableBrowserException("slow and dead");
            })
        .thenThrow(new UnreachableBrowserException("down"));
    SessionHandle handle = register(browser);
    String elementHandle = handle.binding().elements().put(element);

    assertThatThrownBy(
            () ->
                service.elementScreenshot(
                    handle.id(),
                    ALICE,
                    new ElementScreenshotRequest(elementHandle, PngEncoding.BINARY)))
        .isInstanceOf(UnreachableBrowserException.class);
    verify(browser, times(3)).getElementScreenshot(element);
  }

  private SessionHandle register(Browser browser) {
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
    sessions.add(handle.id());
    return handle;
  }
}
