package io.browserservice.api.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.looksee.browser.Browser;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.error.SessionCapExceededException;
import io.browserservice.api.error.SessionNotFoundException;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SessionRegistryTest {

  private SessionRegistry registry;

  @BeforeEach
  void setUp() {
    registry = new SessionRegistry(props(2));
  }

  @Test
  void acquirePermitRespectsCap() {
    registry.acquirePermit();
    registry.acquirePermit();
    assertThatThrownBy(() -> registry.acquirePermit())
        .isInstanceOf(SessionCapExceededException.class);
  }

  @Test
  void releasePermitRestoresCapacity() {
    registry.acquirePermit();
    registry.releasePermit();
    registry.acquirePermit();
    registry.acquirePermit();
    assertThat(registry.availablePermits()).isZero();
  }

  @Test
  void registerAndGetReturnSameHandle() {
    SessionHandle handle = newHandle();
    registry.acquirePermit();
    registry.register(handle);

    assertThat(registry.get(handle.id())).isSameAs(handle);
    assertThat(registry.find(handle.id())).contains(handle);
    assertThat(registry.snapshot()).contains(handle);
    assertThat(registry.size()).isEqualTo(1);
  }

  @Test
  void getUnknownIdThrowsSessionNotFound() {
    assertThatThrownBy(() -> registry.get(UUID.randomUUID()))
        .isInstanceOf(SessionNotFoundException.class);
  }

  @Test
  void findUnknownReturnsEmpty() {
    assertThat(registry.find(UUID.randomUUID())).isEmpty();
  }

  @Test
  void closedHandleIsNotReturned() {
    SessionHandle handle = newHandle();
    registry.acquirePermit();
    registry.register(handle);
    handle.closeOnce();

    assertThatThrownBy(() -> registry.get(handle.id()))
        .isInstanceOf(SessionNotFoundException.class);
    assertThat(registry.find(handle.id())).isEmpty();
  }

  @Test
  void removeClosesAndReleasesPermit() {
    SessionHandle handle = newHandle();
    registry.acquirePermit();
    registry.register(handle);

    boolean removed = registry.remove(handle.id());
    assertThat(removed).isTrue();
    assertThat(registry.availablePermits()).isEqualTo(2);
    assertThat(registry.size()).isZero();
  }

  @Test
  void removeMissingReturnsFalse() {
    assertThat(registry.remove(UUID.randomUUID())).isFalse();
  }

  @Test
  void removeAlreadyClosedReturnsFalseAndDoesNotReleaseAgain() {
    SessionHandle handle = newHandle();
    registry.acquirePermit();
    registry.register(handle);
    handle.closeOnce();
    int baselinePermits = registry.availablePermits();

    boolean removed = registry.remove(handle.id());
    assertThat(removed).isFalse();
    assertThat(registry.availablePermits()).isEqualTo(baselinePermits);
  }

  @Test
  void maxConcurrentReturnsConfiguredValue() {
    assertThat(registry.maxConcurrent()).isEqualTo(2);
  }

  @Test
  void storesAndClosesAnyKindOfSession() {
    FakeSession proxy = new FakeSession("grid-session-1");
    registry.acquirePermit();
    registry.register(proxy);

    assertThat(registry.find(proxy.key(), FakeSession.class)).contains(proxy);
    assertThat(registry.snapshotAll()).containsExactly(proxy);

    assertThat(registry.remove(proxy.key())).isTrue();
    assertThat(proxy.isClosed()).isTrue();
    assertThat(registry.snapshotAll()).isEmpty();
    assertThat(registry.availablePermits()).isEqualTo(2);
    assertThat(registry.remove(proxy.key())).isFalse();
    assertThat(registry.availablePermits()).isEqualTo(2);
  }

  @Test
  void removeByKeyDoesNotReleaseForAnAlreadyClosedSession() {
    FakeSession proxy = new FakeSession("grid-session-1");
    registry.acquirePermit();
    registry.register(proxy);
    proxy.closeOnce();

    assertThat(registry.find(proxy.key(), FakeSession.class)).isEmpty();
    assertThat(registry.remove(proxy.key())).isFalse();
    assertThat(registry.availablePermits()).isEqualTo(1);
  }

  @Test
  void v1LookupsNeverReturnAnotherKindOfSession() {
    // Filed under a key that a /v1 id can spell, so only the type keeps it out.
    UUID id = UUID.randomUUID();
    FakeSession proxy = new FakeSession(id.toString());
    SessionHandle handle = newHandle();
    registry.acquirePermit();
    registry.register(proxy);
    registry.acquirePermit();
    registry.register(handle);

    assertThatThrownBy(() -> registry.get(id)).isInstanceOf(SessionNotFoundException.class);
    assertThat(registry.find(id)).isEmpty();
    assertThat(registry.find(id.toString(), SessionHandle.class)).isEmpty();
    assertThat(registry.snapshot()).containsExactly(handle);
    assertThat(registry.size()).isEqualTo(1);
    assertThat(registry.remove(id)).isFalse();
    assertThat(proxy.isClosed()).isFalse();
    assertThat(registry.snapshotAll()).containsExactlyInAnyOrder(proxy, handle);
    assertThat(registry.availablePermits()).isZero();
  }

  @Test
  void removeByKeyAlsoClosesSessionHandles() {
    SessionHandle handle = newHandle();
    registry.acquirePermit();
    registry.register(handle);

    assertThat(registry.remove(handle.key())).isTrue();
    assertThat(handle.isClosed()).isTrue();
    assertThat(registry.availablePermits()).isEqualTo(2);
  }

  @Test
  void claimedSessionIsHiddenButStillHeld() {
    FakeSession proxy = new FakeSession("grid-session-1");
    registry.acquirePermit();
    registry.register(proxy);

    assertThat(registry.claim(proxy)).isTrue();
    assertThat(registry.claim(proxy)).isFalse();
    assertThat(registry.find(proxy.key(), FakeSession.class)).isEmpty();
    assertThat(registry.snapshotAll()).containsExactly(proxy);
    assertThat(registry.availablePermits()).isEqualTo(1);
    assertThat(proxy.isClosed()).isFalse();

    registry.unclaim(proxy);
    assertThat(registry.find(proxy.key(), FakeSession.class)).contains(proxy);
    assertThat(registry.claim(proxy)).isTrue();
  }

  @Test
  void removedClaimedSessionStaysGoneAfterUnclaim() {
    FakeSession proxy = new FakeSession("grid-session-1");
    registry.acquirePermit();
    registry.register(proxy);
    registry.claim(proxy);

    assertThat(registry.remove(proxy.key())).isTrue();
    registry.unclaim(proxy);

    assertThat(proxy.isClosed()).isTrue();
    assertThat(registry.snapshotAll()).isEmpty();
    assertThat(registry.availablePermits()).isEqualTo(2);
    assertThat(registry.claim(proxy)).isFalse();
  }

  @Test
  void claimRefusesClosedAndReplacedSessions() {
    FakeSession closed = new FakeSession("grid-session-1");
    registry.register(closed);
    closed.closeOnce();
    FakeSession replaced = new FakeSession("grid-session-2");
    registry.register(replaced);
    registry.register(new FakeSession("grid-session-2"));

    assertThat(registry.claim(closed)).isFalse();
    assertThat(registry.claim(replaced)).isFalse();
  }

  /** A session with no driver, as the WebDriver proxy's are. */
  private static final class FakeSession implements ManagedSession {
    private final String key;
    private final Instant createdAt = Instant.now();
    private boolean closed;

    FakeSession(String key) {
      this.key = key;
    }

    @Override
    public String key() {
      return key;
    }

    @Override
    public CallerId owner() {
      return CallerId.of("test-tenant", "alice");
    }

    @Override
    public Instant createdAt() {
      return createdAt;
    }

    @Override
    public Instant lastUsedAt() {
      return createdAt;
    }

    @Override
    public Duration idleTtl() {
      return Duration.ofSeconds(30);
    }

    @Override
    public Duration absoluteTtl() {
      return Duration.ofSeconds(60);
    }

    @Override
    public String auditUrl() {
      return null;
    }

    @Override
    public boolean isClosed() {
      return closed;
    }

    @Override
    public boolean closeOnce() {
      boolean wasOpen = !closed;
      closed = true;
      return wasOpen;
    }
  }

  private static SessionHandle newHandle() {
    return SessionHandle.desktop(
        mock(Browser.class),
        CallerId.of("test-tenant", "alice"),
        BrowserType.CHROME,
        Duration.ofSeconds(30),
        Duration.ofSeconds(60));
  }

  private static EngineProperties props(int max) {
    return new EngineProperties(
        new EngineProperties.SessionProps(10, 60, max, 1000),
        new EngineProperties.SeleniumProps("", 0, 0, 0, false, 0),
        new EngineProperties.AppiumProps("", "", "", 0, 0, 0),
        new EngineProperties.BrowserStackProps(
            false, "", "", "", "", "", "", "", "", "", "", "", false, false, false, 30000, 180000),
        new EngineProperties.WebSocketProps(
            32, 300, 64, 10000, true, 250, true, 1000, true, 2000, 50, 16777216),
        new EngineProperties.SecurityProps(java.util.List.of()));
  }
}
