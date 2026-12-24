package io.browserservice.api.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;
import static org.mockito.Mockito.mock;

import com.looksee.browser.Browser;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.error.SessionBusyException;
import io.browserservice.api.error.SessionNotFoundException;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SessionLocksTest {

  private final SessionStore store = new InMemorySessionStore();

  private SessionLocks locks;
  private SessionHandle handle;

  @BeforeEach
  void setUp() {
    locks = new SessionLocks(props(50), store);
    handle =
        TestSessions.desktop(
            store,
            mock(Browser.class),
            CallerId.of("test-tenant", "alice"),
            BrowserType.CHROME,
            Duration.ofSeconds(10),
            Duration.ofSeconds(60));
  }

  @Test
  void doWithLockAdvancesLastUsedAt() throws InterruptedException {
    Instant before = TestSessions.record(store, handle).lastUsedAt();
    Thread.sleep(2);
    Integer result = locks.doWithLock(handle, h -> 42);
    assertThat(result).isEqualTo(42);
    assertThat(TestSessions.record(store, handle).lastUsedAt())
        .as("op path through doWithLock must bump lastUsedAt")
        .isAfter(before);
    assertThat(handle.binding().lock().isHeldByCurrentThread()).isFalse();
  }

  @Test
  void doWithLockVoidRunsWorkAndReleasesLock() {
    locks.doWithLockVoid(handle, h -> {});
    assertThat(handle.binding().lock().isHeldByCurrentThread()).isFalse();
  }

  @Test
  void sessionBusyWhenLockCannotBeAcquired() throws Exception {
    SessionLocks quickFail = new SessionLocks(props(1), store);
    Thread holder =
        new Thread(
            () -> {
              handle.binding().lock().lock();
              try {
                Thread.sleep(200);
              } catch (InterruptedException ignored) {
              } finally {
                handle.binding().lock().unlock();
              }
            });
    holder.start();
    Thread.sleep(30);
    try {
      assertThatThrownBy(() -> quickFail.doWithLock(handle, h -> "x"))
          .isInstanceOf(SessionBusyException.class);
    } finally {
      holder.join();
    }
  }

  @Test
  void interruptedAcquireMapsToSessionBusy() throws Exception {
    SessionLocks slow = new SessionLocks(props(10_000), store);
    handle.binding().lock().lock();
    try {
      Thread caller =
          new Thread(
              () ->
                  assertThatThrownBy(() -> slow.doWithLock(handle, h -> "x"))
                      .isInstanceOf(SessionBusyException.class));
      caller.start();
      Thread.sleep(30);
      caller.interrupt();
      caller.join();
      assertThat(caller.isAlive()).isFalse();
    } finally {
      handle.binding().lock().unlock();
    }
  }

  @Test
  void commandOnClosedSessionIsRefusedWithoutRunning() {
    store.close(handle.id());

    assertThatThrownBy(() -> locks.doWithLock(handle, h -> fail("must not run")))
        .isInstanceOf(SessionNotFoundException.class);
    assertThat(handle.binding().lock().isLocked()).isFalse();
  }

  private static EngineProperties props(long lockTimeoutMs) {
    return new EngineProperties(
        new EngineProperties.SessionProps(10, 60, 1, lockTimeoutMs),
        new EngineProperties.SeleniumProps("", 0, 0, 0, false, 0),
        new EngineProperties.AppiumProps("", "", "", 0, 0, 0),
        new EngineProperties.BrowserStackProps(
            false, "", "", "", "", "", "", "", "", "", "", "", false, false, false, 30000, 180000),
        new EngineProperties.WebSocketProps(
            32, 300, 64, 10000, true, 250, true, 1000, true, 2000, 50, 16777216),
        new EngineProperties.SecurityProps(java.util.List.of()));
  }
}
