package io.browserservice.api.session;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * The sessions that recently expired, kept on the heap. The oldest are forgotten when there are
 * more than {@link #MAX_REMEMBERED}, and each after {@link #KEPT_FOR}.
 */
final class ExpiredSessions {

  static final int MAX_REMEMBERED = 10_000;
  static final Duration KEPT_FOR = Duration.ofHours(1);

  private final Clock clock;
  private final Map<UUID, SessionLookup.Expired> remembered =
      new LinkedHashMap<>() {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<UUID, SessionLookup.Expired> eldest) {
          return super.size() > MAX_REMEMBERED;
        }
      };

  ExpiredSessions(Clock clock) {
    this.clock = clock;
  }

  synchronized void remember(UUID id, SessionLookup.Expired expired) {
    // Added in the order they expired, so the stale ones are at the front.
    var oldest = remembered.values().iterator();
    while (oldest.hasNext() && isStale(oldest.next())) {
      oldest.remove();
    }
    remembered.put(id, expired);
  }

  /** What is remembered of {@code id}: that it expired, or nothing. */
  synchronized SessionLookup lookup(UUID id) {
    SessionLookup.Expired expired = remembered.get(id);
    if (expired == null || isStale(expired)) {
      return new SessionLookup.Missing();
    }
    return expired;
  }

  synchronized int size() {
    return remembered.size();
  }

  private boolean isStale(SessionLookup.Expired expired) {
    Instant forgetAfter = expired.at().plus(KEPT_FOR);
    return clock.instant().isAfter(forgetAfter);
  }
}
