package io.browserservice.api.gateway;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.browserservice.api.error.RateLimitExceededException;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.web.CallerRateLimiter;
import org.junit.jupiter.api.Test;

class CommandRateLimitTest {

  private final CallerRateLimiter limiter = mock(CallerRateLimiter.class);
  private final CallerId alice = CallerId.of("acme", "alice");

  @Test
  void refusesOnlyWhenEnforced() {
    when(limiter.tryAcquire(any(), any())).thenReturn(7L);

    assertThatCode(() -> new CommandRateLimit(limiter, true, false).admit(alice))
        .doesNotThrowAnyException();
    assertThatThrownBy(() -> new CommandRateLimit(limiter, true, true).admit(alice))
        .isInstanceOf(RateLimitExceededException.class);
  }

  @Test
  void theMainSwitchTurnsOffCountingAndEnforcement() {
    assertThatCode(() -> new CommandRateLimit(limiter, false, true).admit(alice))
        .doesNotThrowAnyException();
    verifyNoInteractions(limiter);
  }
}
