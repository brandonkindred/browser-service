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
 * #execute}); capture has its own pair ({@link #executeCapture}). Retry and timeout are
 * intentionally NOT here — they're per-operation policies: idempotency varies, and a
 * one-size-fits-all timeout would kill legitimate slow operations (navigation, full-page
 * screenshots, user JS). Callers apply a {@link WebDriverRetryPolicies} policy to the public
 * service method when appropriate.
 *
 * <p><strong>Coverage gap:</strong> some WebDriver call sites (notably {@code
 * SessionService.describe} and the WS watchers) currently bypass this guard. Widening coverage is
 * tracked separately.
 *
 * <p><strong>Known limitation:</strong> SmallRye {@code @Timeout} uses {@code Thread.interrupt()}
 * on the worker thread. Selenium's HTTP client doesn't respond to interrupts, so when a caller's
 * {@code @Timeout} fires, the underlying Selenium call keeps running until its own HTTP read
 * timeout (60s by default; see {@code browserservice.selenium.read-timeout-ms}). During that gap
 * the bulkhead permit and per-session lock are still held by the zombie thread. Subsequent requests
 * to the same session can see {@code SessionBusyException}, and four concurrent zombies fully
 * saturate the bulkhead. Mitigations would require moving the guard to {@code @Asynchronous} (with
 * the cost of ThreadLocal/context-propagation work) or lowering the Selenium HTTP read timeout
 * (with the cost of killing legitimate slow operations).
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
  @Bulkhead(4)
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
}
