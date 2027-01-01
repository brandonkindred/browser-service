package io.browserservice.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.looksee.browser.Browser;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.dto.CaptureRequest;
import io.browserservice.api.error.ErrorMapper;
import io.browserservice.api.persistence.BrowserSessionTracker;
import io.browserservice.api.security.DnsResolver;
import io.browserservice.api.security.NavigationPolicy;
import io.browserservice.api.security.UrlSafetyValidator;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.CaptureScreenshotCache;
import io.browserservice.api.session.DriverFactory;
import io.browserservice.api.session.GridPool;
import io.browserservice.api.session.SessionLauncher;
import io.browserservice.api.session.SessionLifecycle;
import io.browserservice.api.session.SessionLocks;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.SessionStore;
import io.browserservice.api.session.TestSessions;
import io.browserservice.api.testsupport.MockScreenshots;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.smallrye.faulttolerance.api.CircuitBreakerMaintenance;
import io.smallrye.faulttolerance.api.CircuitBreakerState;
import jakarta.inject.Inject;
import jakarta.ws.rs.core.Response;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;
import org.eclipse.microprofile.faulttolerance.exceptions.BulkheadException;
import org.eclipse.microprofile.faulttolerance.exceptions.CircuitBreakerOpenException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.remote.UnreachableBrowserException;

/**
 * Runs {@link CaptureService} against the CDI-managed {@link SeleniumGuard}, so the SmallRye
 * breaker and bulkhead interceptors really fire.
 */
@QuarkusTest
@TestProfile(SeleniumGuardTest.NoDbProfile.class)
class CaptureServiceGuardTest {

  @Inject SessionStore store;

  private static final CallerId ALICE = CallerId.of("test-tenant", "alice");
  private static final int BULKHEAD_SIZE = 4;
  private static final int MAX_SESSIONS = 5;

  @Inject SeleniumGuard guard;

  @Inject CircuitBreakerMaintenance maintenance;

  private SessionRegistry registry;
  private DriverFactory drivers;
  private Browser browser;
  private CaptureService service;

  @BeforeEach
  void setUp() {
    maintenance.resetAll();
    EngineProperties props = props();
    registry = TestSessions.registry(props);
    drivers = mock(DriverFactory.class);
    browser = mock(Browser.class);
    MockScreenshots.dispatch(browser);
    when(drivers.create(BrowserType.CHROME))
        .thenReturn(DriverFactory.StartedDriver.unleased(browser));
    DnsResolver dns = host -> new InetAddress[] {InetAddress.getByName("8.8.8.8")};
    service =
        new CaptureService(
            new SessionLauncher(
                new SessionLifecycle(store, registry, TestSessions.noEvents()),
                registry,
                drivers,
                org.mockito.Mockito.mock(GridPool.class),
                props),
            new SessionLifecycle(store, registry, TestSessions.noEvents()),
            store,
            new CaptureScreenshotCache(props, 1 << 20, new SimpleMeterRegistry()),
            new NavigationPolicy(new UrlSafetyValidator(props, new SimpleMeterRegistry(), dns)),
            new ScreenshotRenderer(new SimpleMeterRegistry()),
            new SessionExecutor(store, registry, new SessionLocks(props, store), guard),
            mock(BrowserSessionTracker.class));
  }

  @Test
  void fullCaptureBulkheadRejectsCaptureAndReleasesSession() throws Exception {
    whileSaturated(
        guard::executeCapture,
        () -> {
          Throwable rejected = catchThrowable(this::capture);

          assertThat(rejected).isInstanceOf(BulkheadException.class);
          assertMapped(rejected, "concurrency_exceeded");
          assertSessionCleanedUp();
          // Browser and element operations keep their own slots.
          assertThat(guard.execute(() -> "click")).isEqualTo("click");
        });
  }

  @Test
  void fullOperationsBulkheadDoesNotBlockCapture() throws Exception {
    whileSaturated(
        guard::execute,
        () -> assertThat(guard.executeCapture(() -> "capture")).isEqualTo("capture"));
  }

  @Test
  void transportFailuresOpenOnlyTheCaptureBreaker() {
    doThrow(new UnreachableBrowserException("kaboom"))
        .when(browser)
        .navigateTo("https://example.com");
    for (int i = 0; i < 20; i++) {
      assertThat(catchThrowable(this::capture)).isInstanceOf(UnreachableBrowserException.class);
    }

    assertThat(maintenance.currentState("selenium-capture")).isEqualTo(CircuitBreakerState.OPEN);
    assertThat(maintenance.currentState("selenium")).isEqualTo(CircuitBreakerState.CLOSED);
  }

  @Test
  void openCaptureBreakerRejectsCaptureAndReleasesSession() {
    for (int i = 0; i < 20; i++) {
      catchThrowable(
          () ->
              guard.executeCapture(
                  () -> {
                    throw new UnreachableBrowserException("kaboom");
                  }));
    }

    Throwable rejected = catchThrowable(this::capture);

    assertThat(rejected).isInstanceOf(CircuitBreakerOpenException.class);
    assertMapped(rejected, "selenium_circuit_open");
    verify(browser, never()).navigateTo("https://example.com");
    assertSessionCleanedUp();
  }

  private void capture() {
    service.capture(
        new CaptureRequest("https://example.com", BrowserType.CHROME, null, null, null, null),
        ALICE);
  }

  private void assertSessionCleanedUp() {
    verify(browser).close();
    assertThat(registry.size()).isZero();
    assertThat(registry.availablePermits()).isEqualTo(MAX_SESSIONS);
  }

  private static void assertMapped(Throwable rejected, String code) {
    ErrorMapper.Mapped mapped = ErrorMapper.map(rejected, "req");
    assertThat(mapped.status()).isEqualTo(Response.Status.SERVICE_UNAVAILABLE);
    assertThat(mapped.body().code()).isEqualTo(code);
  }

  /** Runs {@code assertions} while every slot of the bulkhead behind {@code entry} is held. */
  private static void whileSaturated(
      Function<Supplier<Boolean>, Boolean> entry, Runnable assertions) throws Exception {
    CountDownLatch entered = new CountDownLatch(BULKHEAD_SIZE);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(BULKHEAD_SIZE);
    try {
      List<Future<Boolean>> holders = new ArrayList<>();
      for (int i = 0; i < BULKHEAD_SIZE; i++) {
        holders.add(
            pool.submit(
                () ->
                    entry.apply(
                        () -> {
                          entered.countDown();
                          return await(release);
                        })));
      }
      assertThat(await(entered)).isTrue();

      assertions.run();

      release.countDown();
      for (Future<Boolean> holder : holders) {
        assertThat(holder.get(10, TimeUnit.SECONDS)).isTrue();
      }
    } finally {
      release.countDown();
      pool.shutdownNow();
    }
  }

  private static boolean await(CountDownLatch latch) {
    try {
      return latch.await(10, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  private static EngineProperties props() {
    return new EngineProperties(
        new EngineProperties.SessionProps(10, 60, MAX_SESSIONS, 5000),
        new EngineProperties.SeleniumProps("", 0, 0),
        new EngineProperties.AppiumProps("", 0, 0),
        new EngineProperties.BrowserStackProps(
            false, "", "", "", "", "", "", "", "", "", "", "", false, false, false, 30000, 180000),
        new EngineProperties.WebSocketProps(
            32, 300, 64, 10000, true, 250, true, 1000, true, 2000, 16777216),
        new EngineProperties.SecurityProps(java.util.List.of()));
  }
}
