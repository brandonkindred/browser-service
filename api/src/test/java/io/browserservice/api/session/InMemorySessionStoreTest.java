package io.browserservice.api.session;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class InMemorySessionStoreTest extends SessionStoreContractTest {

  @Override
  protected Function<String, SessionStore> newBackend() {
    ConcurrentHashMap<UUID, InMemorySessionStore.Entry> sessions = new ConcurrentHashMap<>();
    ExpiredSessions expired = new ExpiredSessions(Clock.systemUTC());
    return pod -> new InMemorySessionStore(pod, sessions, expired);
  }

  @Test
  void eachProcessGetsItsOwnPodId() {
    assertThat(new InMemorySessionStore().podId()).isNotEqualTo(new InMemorySessionStore().podId());
  }

  @Test
  void forgetsExpiredSessionsAfterTheirTime() {
    Instant at = Instant.parse("2026-01-01T00:00:00Z");
    AtomicReference<Instant> now = new AtomicReference<>(at);
    ExpiredSessions expired = new ExpiredSessions(clockReading(now));
    UUID id = UUID.randomUUID();
    expired.remember(id, expiredAt(at));

    now.set(at.plus(ExpiredSessions.KEPT_FOR));
    assertThat(expired.lookup(id)).isEqualTo(expiredAt(at));

    now.set(at.plus(ExpiredSessions.KEPT_FOR).plusMillis(1));
    assertThat(expired.lookup(id)).isEqualTo(new SessionLookup.Missing());

    expired.remember(UUID.randomUUID(), expiredAt(now.get()));
    assertThat(expired.size()).isEqualTo(1);
  }

  @Test
  void forgetsTheOldestWhenFull() {
    Instant at = Instant.now();
    ExpiredSessions expired = new ExpiredSessions(Clock.fixed(at, ZoneOffset.UTC));
    UUID first = UUID.randomUUID();
    expired.remember(first, expiredAt(at));
    for (int i = 0; i < ExpiredSessions.MAX_REMEMBERED; i++) {
      expired.remember(UUID.randomUUID(), expiredAt(at));
    }

    assertThat(expired.size()).isEqualTo(ExpiredSessions.MAX_REMEMBERED);
    assertThat(expired.lookup(first)).isEqualTo(new SessionLookup.Missing());
  }

  private static SessionLookup.Expired expiredAt(Instant at) {
    return new SessionLookup.Expired(
        CallerId.of("test-tenant", "alice"), SessionRecord.ExpiryReason.IDLE, at);
  }

  private static Clock clockReading(AtomicReference<Instant> now) {
    return new Clock() {
      @Override
      public ZoneId getZone() {
        return ZoneOffset.UTC;
      }

      @Override
      public Clock withZone(ZoneId zone) {
        return this;
      }

      @Override
      public Instant instant() {
        return now.get();
      }
    };
  }
}
