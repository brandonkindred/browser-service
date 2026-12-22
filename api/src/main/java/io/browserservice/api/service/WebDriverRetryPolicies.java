package io.browserservice.api.service;

import io.browserservice.api.error.ApiException;
import io.smallrye.common.annotation.Identifier;
import io.smallrye.faulttolerance.api.FaultTolerance;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import java.time.temporal.ChronoUnit;
import org.openqa.selenium.remote.UnreachableBrowserException;

/**
 * The retry/timeout policies for WebDriver operations. Apply one to a service method with
 * {@code @ApplyFaultTolerance(WebDriverRetryPolicies.RETRY_WITH_TIMEOUT)} or {@code
 * WebDriverRetryPolicies.RETRY}. The policy wraps the whole method, so the owner check, the {@link
 * SeleniumGuard} and the session lock all run again on every attempt. Only idempotent operations
 * should use it.
 *
 * <p>{@code @ApplyFaultTolerance} replaces every other fault tolerance annotation on the method:
 * SmallRye ignores them rather than combining them.
 *
 * <p>Retry is narrowed to the one genuinely transient failure: {@link UnreachableBrowserException}.
 * The breaker counts a broader set (also NoSuchSessionException) because it cares about the
 * "Selenium dropped many sessions" pattern, but at retry-time NSE isn't transient — re-running
 * immediately won't bring the session back. Retrying on page-state WebDriverException subclasses
 * (UnhandledAlert, Stale, JavascriptException, …) would just burn ~14s on deterministic failures.
 *
 * <p>maxDuration is a best-effort total-time budget: no new retry is SCHEDULED past 22s but an
 * in-flight attempt runs to completion. 22s = 3 × 7s timeout + 2 × ≤350ms delay, so all three
 * attempts can fire. The timeout is 7s, not 5s, to clear the 5s session lock-acquire-timeout — a
 * tied 5/5 race would mask SessionBusyException (409) as selenium_call_timeout (504).
 */
@ApplicationScoped
public class WebDriverRetryPolicies {

  /** Retry, with a timeout on each attempt. */
  public static final String RETRY_WITH_TIMEOUT = "webdriver-retry-timeout";

  /** Retry only, for operations such as screenshots that may legitimately run long. */
  public static final String RETRY = "webdriver-retry";

  @Produces
  @Identifier(RETRY_WITH_TIMEOUT)
  static final FaultTolerance<Object> RETRY_WITH_TIMEOUT_POLICY =
      retrying(RETRY_WITH_TIMEOUT).withTimeout().duration(7, ChronoUnit.SECONDS).done().build();

  @Produces
  @Identifier(RETRY)
  static final FaultTolerance<Object> RETRY_POLICY = retrying(RETRY).build();

  private static FaultTolerance.Builder<Object, FaultTolerance<Object>> retrying(String name) {
    return FaultTolerance.<Object>create()
        // Without a description SmallRye records no metrics for the policy.
        .withDescription(name)
        .withRetry()
        .maxRetries(2)
        .delay(250, ChronoUnit.MILLIS)
        .jitter(100, ChronoUnit.MILLIS)
        .maxDuration(22, ChronoUnit.SECONDS)
        .retryOn(UnreachableBrowserException.class)
        .abortOn(ApiException.class)
        .done();
  }
}
