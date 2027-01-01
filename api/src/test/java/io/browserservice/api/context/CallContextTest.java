package io.browserservice.api.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.browserservice.api.session.CallerId;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

class CallContextTest {

  private static final CallContext FULL =
      CallContext.of("request-1")
          .authenticated(CallerId.of("t", "alice"), "jti-1", "203.0.113.9", "6.6.6.6");

  @AfterEach
  void close() {
    CallContext.close();
  }

  @Test
  void openBindsTheFactsAndCopiesThemToTheLoggingContext() {
    CallContext.open(FULL);

    assertThat(CallContext.current()).isEqualTo(FULL);
    assertThat(MDC.get("requestId")).isEqualTo("request-1");
    assertThat(MDC.get("audit.jti")).isEqualTo("jti-1");
    assertThat(MDC.get("audit.clientIp")).isEqualTo("203.0.113.9");
    assertThat(MDC.get("audit.forwardedFor")).isEqualTo("6.6.6.6");
  }

  @Test
  void nothingLeaksIntoTheNextRequestOnTheSameThread() {
    CallContext.open(FULL);
    CallContext.close();

    assertThat(CallContext.current()).isNull();
    assertThat(MDC.get("requestId")).isNull();
    assertThat(MDC.get("audit.jti")).isNull();

    // Even a request that was never closed is fully replaced.
    CallContext.open(FULL);
    CallContext.open(CallContext.of("request-2"));

    assertThat(CallContext.current()).isEqualTo(CallContext.of("request-2"));
    assertThat(MDC.get("audit.jti")).isNull();
    assertThat(MDC.get("audit.clientIp")).isNull();
    assertThat(MDC.get("audit.forwardedFor")).isNull();
  }

  @Test
  void runAsPutsTheOwnContextBackEvenWhenTheActionFails() {
    CallContext.open(CallContext.of("own"));
    AtomicReference<CallContext> seen = new AtomicReference<>();

    assertThatThrownBy(
            () ->
                CallContext.runAs(
                    FULL,
                    () -> {
                      seen.set(CallContext.current());
                      throw new IllegalStateException("boom");
                    }))
        .isInstanceOf(IllegalStateException.class);

    assertThat(seen.get()).isEqualTo(FULL);
    assertThat(CallContext.current()).isEqualTo(CallContext.of("own"));
  }

  @Test
  void thePageUrlIsTakenOnceAndNeverReachesTheNextRequest() {
    CallContext.open(FULL);
    CallContext.observePageUrl("http://example.test/a");

    assertThat(CallContext.takePageUrl()).isEqualTo("http://example.test/a");
    assertThat(CallContext.takePageUrl()).isNull();
    assertThat(CallContext.current()).isEqualTo(FULL);

    CallContext.observePageUrl(null);
    assertThat(CallContext.current().pageUrl()).isEmpty();
    CallContext.open(CallContext.of("request-2"));
    assertThat(CallContext.takePageUrl()).isNull();
  }

  @Test
  void pageUrlSeenOutsideRequestIsDropped() {
    CallContext.observePageUrl("http://example.test/a");

    assertThat(CallContext.current()).isNull();
    assertThat(CallContext.takePageUrl()).isNull();
  }
}
