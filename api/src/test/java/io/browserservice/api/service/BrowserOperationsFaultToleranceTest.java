package io.browserservice.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.looksee.browser.Browser;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.dto.ExecuteRequest;
import io.browserservice.api.dto.NavigateRequest;
import io.browserservice.api.dto.ScreenshotStrategy;
import io.browserservice.api.dto.ScrollMode;
import io.browserservice.api.dto.ScrollRequest;
import io.browserservice.api.error.SessionNotFoundException;
import io.browserservice.api.error.UpstreamUnavailableException;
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
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.LockSupport;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.eclipse.microprofile.faulttolerance.exceptions.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.remote.UnreachableBrowserException;

/**
 * Calls the CDI-managed {@link BrowserOperationsService} so the fault-tolerance interceptor fires,
 * and observes the policy through the number and timing of driver calls. The plain unit tests
 * construct the service with {@code new} and therefore bypass it.
 */
@QuarkusTest
@TestProfile(SeleniumGuardTest.NoDbProfile.class)
class BrowserOperationsFaultToleranceTest {

  @Inject SessionStore store;

  private static final CallerId ALICE = CallerId.of("test-tenant", "alice");

  @Inject BrowserOperationsService service;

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
  void getSourceRetriesUnreachableBrowser() {
    Browser browser = browser();
    List<Long> attempts = new ArrayList<>();
    when(browser.getSource()).thenAnswer(call -> unreachable(attempts));
    UUID id = register(browser);

    assertRetried(() -> service.getSource(id, ALICE), attempts);
  }

  @Test
  void getStatusRetriesUnreachableBrowser() {
    Browser browser = browser();
    List<Long> attempts = new ArrayList<>();
    when(browser.getSource()).thenAnswer(call -> unreachable(attempts));
    UUID id = register(browser);

    assertRetried(() -> service.getStatus(id, ALICE), attempts);
  }

  @Test
  void getViewportRetriesUnreachableBrowser() {
    Browser browser = browser();
    List<Long> attempts = new ArrayList<>();
    when(browser.getViewportScrollOffset()).thenAnswer(call -> unreachable(attempts));
    UUID id = register(browser);

    assertRetried(() -> service.getViewport(id, ALICE), attempts);
  }

  @Test
  void pageScreenshotRetriesUnreachableBrowser() throws IOException {
    Browser browser = browser();
    List<Long> attempts = new ArrayList<>();
    when(browser.getViewportScreenshot()).thenAnswer(call -> unreachable(attempts));
    UUID id = register(browser);

    assertRetried(() -> service.pageScreenshot(id, ALICE, ScreenshotStrategy.VIEWPORT), attempts);
  }

  @Test
  void retryRecoversWhenTheBrowserComesBack() {
    Browser browser = browser();
    when(browser.getSource())
        .thenThrow(new UnreachableBrowserException("blip"))
        .thenReturn("<html/>");

    assertThat(service.getSource(register(browser), ALICE).source()).isEqualTo("<html/>");
    verify(browser, times(2)).getSource();
  }

  @Test
  void otherWebDriverErrorsAreNotRetried() {
    Browser browser = browser();
    when(browser.getSource()).thenThrow(new WebDriverException("page state"));
    UUID id = register(browser);

    assertThatThrownBy(() -> service.getSource(id, ALICE))
        .isExactlyInstanceOf(WebDriverException.class);
    verify(browser, times(1)).getSource();
  }

  @Test
  void apiExceptionAbortsEvenWhenCausedByUnreachableBrowser() {
    Browser browser = browser();
    when(browser.getSource())
        .thenThrow(
            new UpstreamUnavailableException("upstream", new UnreachableBrowserException("x")));
    UUID id = register(browser);

    assertThatThrownBy(() -> service.getSource(id, ALICE))
        .isInstanceOf(UpstreamUnavailableException.class);
    verify(browser, times(1)).getSource();
  }

  @Test
  void ownerCheckRunsAgainOnEveryAttempt() {
    Browser browser = browser();
    UUID id = register(browser);
    when(browser.getSource())
        .thenAnswer(
            call -> {
              registry.remove(id);
              throw new UnreachableBrowserException("gone");
            });

    assertThatThrownBy(() -> service.getSource(id, ALICE))
        .isInstanceOf(SessionNotFoundException.class);
    verify(browser, times(1)).getSource();
  }

  @Test
  void operationsWithoutThePolicyAreAttemptedOnce() {
    Browser browser = browser();
    org.mockito.Mockito.doThrow(new UnreachableBrowserException("down"))
        .when(browser)
        .navigateTo(any());
    org.mockito.Mockito.doThrow(new UnreachableBrowserException("down"))
        .when(browser)
        .scrollToTopOfPage();
    UUID id = register(browser);

    assertThatThrownBy(
            () -> service.navigate(id, ALICE, new NavigateRequest("http://93.184.216.34/", null)))
        .isInstanceOf(UnreachableBrowserException.class);
    assertThatThrownBy(
            () -> service.scroll(id, ALICE, new ScrollRequest(ScrollMode.TO_TOP, null, null)))
        .isInstanceOf(UnreachableBrowserException.class);
    // The mocked driver is not a JavascriptExecutor, so this fails before reaching Selenium.
    assertThatThrownBy(() -> service.executeScript(id, ALICE, new ExecuteRequest("1", null)))
        .isInstanceOf(ClassCastException.class);

    verify(browser, times(1)).navigateTo(any());
    verify(browser, times(1)).scrollToTopOfPage();
  }

  /**
   * Run concurrently because each case takes several seconds; four callers stay within the
   * bulkhead.
   */
  @Test
  void timeoutAppliesToReadsButNotScreenshotsAndRetriesStopAtTheBudget() throws Exception {
    Browser source = browser();
    when(source.getSource()).thenAnswer(call -> sleepThen(20_000, "late"));
    UUID sourceId = register(source);
    Browser status = browser();
    when(status.getSource()).thenAnswer(call -> sleepThen(20_000, "late"));
    UUID statusId = register(status);
    Browser viewport = browser();
    when(viewport.getDriver().manage()).thenAnswer(call -> sleepThen(20_000, null));
    UUID viewportId = register(viewport);

    // 12s per attempt: longer than the 7s timeout, and the second attempt ends past the 22s
    // budget so no third one is scheduled.
    Browser screenshot = browser();
    when(screenshot.getViewportScreenshot())
        .thenAnswer(
            call -> {
              sleepThen(12_000, null);
              throw new UnreachableBrowserException("slow and dead");
            });
    UUID screenshotId = register(screenshot);

    ExecutorService pool = Executors.newFixedThreadPool(4);
    try {
      List<CompletableFuture<Void>> timedOut =
          List.of(
              CompletableFuture.runAsync(() -> service.getSource(sourceId, ALICE), pool),
              CompletableFuture.runAsync(() -> service.getStatus(statusId, ALICE), pool),
              CompletableFuture.runAsync(() -> service.getViewport(viewportId, ALICE), pool));
      CompletableFuture<Void> budget =
          CompletableFuture.runAsync(
              () ->
                  assertThatThrownBy(
                          () ->
                              service.pageScreenshot(
                                  screenshotId, ALICE, ScreenshotStrategy.VIEWPORT))
                      .isInstanceOf(UnreachableBrowserException.class),
              pool);

      for (CompletableFuture<Void> call : timedOut) {
        assertThatThrownBy(call::join).hasCauseInstanceOf(TimeoutException.class);
      }
      budget.join();
    } finally {
      pool.shutdownNow();
    }

    verify(source, times(1)).getSource();
    verify(status, times(1)).getSource();
    verify(screenshot, times(2)).getViewportScreenshot();
  }

  /**
   * The policy is synchronous, so the caller's thread is the one inside Selenium. A call that
   * ignores interrupts (as Selenium's HTTP client does) keeps the caller waiting until it returns;
   * only then is the timeout reported.
   */
  @Test
  void timeoutIsReportedOnlyAfterAnUninterruptibleCallReturns() {
    Browser browser = browser();
    when(browser.getSource()).thenAnswer(call -> blockIgnoringInterrupts(Duration.ofSeconds(9)));
    UUID id = register(browser);

    long start = System.nanoTime();
    assertThatThrownBy(() -> service.getSource(id, ALICE)).isInstanceOf(TimeoutException.class);

    assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThan(Duration.ofSeconds(8));
    verify(browser, times(1)).getSource();
  }

  private static String blockIgnoringInterrupts(Duration duration) {
    long end = System.nanoTime() + duration.toNanos();
    while (System.nanoTime() < end) {
      LockSupport.parkNanos(end - System.nanoTime());
    }
    return "late";
  }

  private static void assertRetried(ThrowingCallable call, List<Long> attempts) {
    assertThatThrownBy(call).isInstanceOf(UnreachableBrowserException.class);

    assertThat(attempts).hasSize(3);
    for (int i = 1; i < attempts.size(); i++) {
      // 250ms delay with 100ms jitter.
      assertThat(Duration.ofNanos(attempts.get(i) - attempts.get(i - 1)))
          .isBetween(Duration.ofMillis(140), Duration.ofSeconds(2));
    }
  }

  private static <T> T unreachable(List<Long> attempts) {
    attempts.add(System.nanoTime());
    throw new UnreachableBrowserException("down");
  }

  private static <T> T sleepThen(long millis, T value) throws InterruptedException {
    Thread.sleep(millis);
    return value;
  }

  private static Browser browser() {
    Browser browser = mock(Browser.class);
    MockScreenshots.dispatch(browser);
    WebDriver driver = mock(WebDriver.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
    when(browser.getDriver()).thenReturn(driver);
    return browser;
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
    sessions.add(handle.id());
    return handle.id();
  }
}
