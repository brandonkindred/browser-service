package io.browserservice.api.session;

import static org.assertj.core.api.Assertions.assertThat;

import io.browserservice.api.session.SessionRecord.ExpiryReason;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class SessionDeadlinesTest {

  private static final Instant CREATED = Instant.parse("2026-01-01T00:00:00Z");

  /** Deadlines of a session last used 5s after it was opened. */
  private static SessionDeadlines deadlines(long idleSeconds, long absoluteSeconds) {
    return new SessionDeadlines(
        CREATED,
        CREATED.plusSeconds(5),
        Duration.ofSeconds(idleSeconds),
        Duration.ofSeconds(absoluteSeconds));
  }

  @Test
  void idleFirst() {
    SessionDeadlines deadlines = deadlines(10, 60);

    assertThat(deadlines.expiresAt()).isEqualTo(CREATED.plusSeconds(15));
    assertThat(deadlines.expiryReason()).isEqualTo(ExpiryReason.IDLE);
    assertThat(deadlines.isExpired(CREATED.plusSeconds(16))).isTrue();
    assertThat(deadlines.isPastAbsoluteLimit(CREATED.plusSeconds(16))).isFalse();
  }

  @Test
  void absoluteFirst() {
    SessionDeadlines deadlines = deadlines(60, 10);

    assertThat(deadlines.expiresAt()).isEqualTo(CREATED.plusSeconds(10));
    assertThat(deadlines.expiryReason()).isEqualTo(ExpiryReason.ABSOLUTE);
    assertThat(deadlines.isExpired(CREATED.plusSeconds(11))).isTrue();
    assertThat(deadlines.isPastAbsoluteLimit(CREATED.plusSeconds(11))).isTrue();
  }

  @Test
  void tieIsIdle() {
    SessionDeadlines deadlines = deadlines(10, 15);

    assertThat(deadlines.expiresAt()).isEqualTo(CREATED.plusSeconds(15));
    assertThat(deadlines.expiryReason()).isEqualTo(ExpiryReason.IDLE);
  }

  @Test
  void neitherPassed() {
    SessionDeadlines deadlines = deadlines(10, 60);
    Instant idleDeadline = CREATED.plusSeconds(15);

    assertThat(deadlines.isExpired(idleDeadline)).isFalse();
    assertThat(deadlines.isPastAbsoluteLimit(idleDeadline)).isFalse();
  }
}
