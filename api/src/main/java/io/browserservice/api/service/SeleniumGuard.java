package io.browserservice.api.service;

import io.browserservice.api.error.UpstreamUnavailableException;
import io.smallrye.faulttolerance.api.CircuitBreakerName;
import jakarta.enterprise.context.ApplicationScoped;
import java.time.temporal.ChronoUnit;
import java.util.function.Supplier;
import org.eclipse.microprofile.faulttolerance.Bulkhead;
import org.eclipse.microprofile.faulttolerance.CircuitBreaker;
import org.openqa.selenium.NoSuchSessionException;
import org.openqa.selenium.remote.UnreachableBrowserException;

/**
 * Shared fault-tolerance guard around the WebDriver-touching operations exposed by {@link
 * BrowserOperationsService}, {@link ElementOperationsService}, {@link AlertService} and {@link
 * CaptureService}.
 *
 * <p>Browser, element and alert operations share one circuit breaker and bulkhead ({@link
 * #execute}); capture has its own pair ({@link #executeCapture}), and so do {@code /wd/hub}
 * commands ({@link #executeProxy}). Retry and timeout are intentionally NOT here — they're
 * per-operation policies: idempotency varies, and a one-size-fits-all timeout would kill legitimate
 * slow operations (navigation, full-page screenshots, user JS). Callers apply a {@link
 * WebDriverRetryPolicies} policy to the public service method when appropriate.
 *
 * <p><strong>Not covered:</strong> session create and close, on either surface, and the WS watchers
 * do not run under this guard.
 *
 * <p>The {@code @Bulkhead} values are overridden by the {@code browserservice.bulkhead.*} settings
 * (see {@code application.properties}).
 *
 * <p>Timeouts, retries, bulkheads and their limitations are described in {@code
 * docs/fault-tolerance.md}.
 */
@ApplicationScoped
public class SeleniumGuard {

  /** Runs {@code op} under the shared circuit breaker and bulkhead. */
  @CircuitBreaker(
      requestVolumeThreshold = 20,
      failureRatio = 0.5,
      delay = 30,
      delayUnit = ChronoUnit.SECONDS,
      successThreshold = 2,
      // Narrow whitelist: only explicit transport / server-side failures count toward the breaker.
      // Anything else (the dozens of WebDriverException subclasses that represent page-state or
      // user errors — UnhandledAlert, StaleElement, JavascriptException, ElementNotInteractable,
      // ElementClickIntercepted, InvalidSelector, NoSuchElement, page-load TimeoutException, …)
      // passes through as breaker-neutral. The tradeoff: slightly less sensitive to oddball
      // Selenium failure modes that don't surface as one of the listed classes, in exchange for
      // not tripping on chatty buggy clients (false-positive trips were the bug that motivated
      // this narrowing — see the earlier review iterations on #110).
      // (SessionNotCreatedException isn't here — session creation happens in SessionService,
      // outside the guard, so it can't be observed from inside execute().)
      failOn = {
        UnreachableBrowserException.class,
        NoSuchSessionException.class,
        UpstreamUnavailableException.class
      })
  @CircuitBreakerName("selenium")
  @Bulkhead(10)
  public <T> T execute(Supplier<T> op) {
    return op.get();
  }

  /**
   * Runs {@code op} under the capture circuit breaker and bulkhead, both separate from {@link
   * #execute}: slow full-page captures must not take the slots that clicks and navigation need.
   *
   * <p>The breaker is deliberately not shared with {@code "selenium"}. SmallRye keeps one breaker
   * per annotated method, and capture failures or slow half-open trial calls should not reject
   * browser and element operations. Thresholds and {@code failOn} mirror {@link #execute}.
   */
  @CircuitBreaker(
      requestVolumeThreshold = 20,
      failureRatio = 0.5,
      delay = 30,
      delayUnit = ChronoUnit.SECONDS,
      successThreshold = 2,
      failOn = {
        UnreachableBrowserException.class,
        NoSuchSessionException.class,
        UpstreamUnavailableException.class
      })
  @CircuitBreakerName("selenium-capture")
  @Bulkhead(4)
  public <T> T executeCapture(Supplier<T> op) {
    return op.get();
  }

  /**
   * Runs a proxied {@code /wd/hub} command under its own circuit breaker and bulkhead, so that
   * proxy traffic cannot take the slots that {@code /v1} needs. The proxy reports a WebDriver error
   * as a response, not an exception, so only a failure to reach the grid counts against the
   * breaker.
   */
  @CircuitBreaker(
      requestVolumeThreshold = 20,
      failureRatio = 0.5,
      delay = 30,
      delayUnit = ChronoUnit.SECONDS,
      successThreshold = 2,
      failOn = UpstreamUnavailableException.class)
  @CircuitBreakerName("selenium-proxy")
  @Bulkhead(10)
  public <T> T executeProxy(Supplier<T> op) {
    return op.get();
  }
}
