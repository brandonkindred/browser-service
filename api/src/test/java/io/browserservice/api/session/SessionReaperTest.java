package io.browserservice.api.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.looksee.browser.Browser;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.persistence.BrowserSessionEntity.ClosedReason;
import io.browserservice.api.persistence.BrowserSessionTracker;
import io.browserservice.api.session.SessionRecord.ExpiryReason;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.SimpleFormatter;
import org.jboss.logmanager.LogContext;
import org.junit.jupiter.api.Test;

class SessionReaperTest {

  private final SessionStore store = new InMemorySessionStore();
  private final ProxySessionCloser proxies = mock(ProxySessionCloser.class);

  @Test
  void reapClosesExpiredHandlesAndLeavesActiveOnes() throws Exception {
    SessionRegistry registry = TestSessions.registry(props());
    BrowserSessionTracker tracker = mock(BrowserSessionTracker.class);
    MeterRegistry meters = new SimpleMeterRegistry();

    SessionHandle expired =
        TestSessions.desktop(
            store,
            mock(Browser.class),
            CallerId.of("test-tenant", "alice"),
            BrowserType.CHROME,
            Duration.ofMillis(1),
            Duration.ofSeconds(60));
    SessionHandle active =
        TestSessions.desktop(
            store,
            mock(Browser.class),
            CallerId.of("test-tenant", "alice"),
            BrowserType.CHROME,
            Duration.ofSeconds(60),
            Duration.ofSeconds(60));

    registry.acquirePermit();
    registry.register(expired);
    registry.acquirePermit();
    registry.register(active);

    Thread.sleep(10);

    new SessionReaper(
            new SessionLifecycle(store, registry, TestSessions.bookkeeping(tracker, meters)),
            store,
            registry,
            meters,
            proxies)
        .reap();

    assertThat(registry.find(expired.id())).isEmpty();
    assertThat(registry.find(active.id())).isPresent();
    verify(tracker).recordReap(expired.id(), ClosedReason.REAPED_IDLE);
    verify(tracker, never()).recordReap(active.id(), ClosedReason.REAPED_IDLE);
    verify(tracker, never()).recordReap(active.id(), ClosedReason.REAPED_ABSOLUTE);
    assertThat(reapedCount(meters, "idle")).isEqualTo(1.0);
    assertThat(reapedCount(meters, "absolute")).isZero();
  }

  @Test
  void reapDistinguishesAbsoluteTtlExpiry() throws Exception {
    SessionRegistry registry = TestSessions.registry(props());
    BrowserSessionTracker tracker = mock(BrowserSessionTracker.class);
    MeterRegistry meters = new SimpleMeterRegistry();

    SessionHandle absoluteExpired =
        TestSessions.desktop(
            store,
            mock(Browser.class),
            CallerId.of("test-tenant", "alice"),
            BrowserType.CHROME,
            Duration.ofSeconds(60),
            Duration.ofMillis(1));
    registry.acquirePermit();
    registry.register(absoluteExpired);

    Thread.sleep(10);

    new SessionReaper(
            new SessionLifecycle(store, registry, TestSessions.bookkeeping(tracker, meters)),
            store,
            registry,
            meters,
            proxies)
        .reap();

    verify(tracker).recordReap(absoluteExpired.id(), ClosedReason.REAPED_ABSOLUTE);
    assertThat(reapedCount(meters, "absolute")).isEqualTo(1.0);
    assertThat(reapedCount(meters, "idle")).isZero();
  }

  @Test
  void reapLogLineNamesOwnerAndReason() throws Exception {
    SessionRegistry registry = TestSessions.registry(props());
    BrowserSessionTracker tracker = mock(BrowserSessionTracker.class);
    MeterRegistry meters = new SimpleMeterRegistry();
    SessionHandle expired =
        TestSessions.desktop(
            store,
            mock(Browser.class),
            CallerId.of("test-tenant", "alice"),
            BrowserType.CHROME,
            Duration.ofMillis(1),
            Duration.ofSeconds(60));
    registry.acquirePermit();
    registry.register(expired);
    Thread.sleep(10);

    List<LogRecord> records = new CopyOnWriteArrayList<>();
    Handler capture =
        new Handler() {
          @Override
          public void publish(LogRecord record) {
            records.add(record);
          }

          @Override
          public void flush() {}

          @Override
          public void close() {}
        };
    org.jboss.logmanager.Logger reaperLogger =
        LogContext.getLogContext().getLogger(SessionReaper.class.getName());
    reaperLogger.addHandler(capture);
    try {
      new SessionReaper(
              new SessionLifecycle(store, registry, TestSessions.bookkeeping(tracker, meters)),
              store,
              registry,
              meters,
              proxies)
          .reap();
    } finally {
      reaperLogger.removeHandler(capture);
    }

    assertThat(records)
        .anySatisfy(
            record -> {
              assertThat(record.getLevel().intValue())
                  .isEqualTo(java.util.logging.Level.INFO.intValue());
              assertThat(new SimpleFormatter().formatMessage(record))
                  .contains("owner=test-tenant:alice")
                  .contains("reason=idle");
            });
  }

  @Test
  void reapSkipsAlreadyClosedHandles() {
    SessionRegistry registry = TestSessions.registry(props());
    BrowserSessionTracker tracker = mock(BrowserSessionTracker.class);
    MeterRegistry meters = new SimpleMeterRegistry();
    SessionHandle handle =
        TestSessions.desktop(
            store,
            mock(Browser.class),
            CallerId.of("test-tenant", "alice"),
            BrowserType.CHROME,
            Duration.ofSeconds(60),
            Duration.ofSeconds(60));
    registry.acquirePermit();
    registry.register(handle);
    handle.closeOnce();

    new SessionReaper(
            new SessionLifecycle(store, registry, TestSessions.bookkeeping(tracker, meters)),
            store,
            registry,
            meters,
            proxies)
        .reap();

    assertThat(registry.find(handle.id())).isEmpty();
    verify(tracker, never()).recordReap(any(UUID.class), any(ClosedReason.class));
    assertThat(reapedCount(meters, "idle")).isZero();
    assertThat(reapedCount(meters, "absolute")).isZero();
  }

  @Test
  void activeGaugeReflectsRegistrySize() {
    SessionRegistry registry = TestSessions.registry(props());
    BrowserSessionTracker tracker = mock(BrowserSessionTracker.class);
    MeterRegistry meters = new SimpleMeterRegistry();
    new SessionReaper(
        new SessionLifecycle(store, registry, TestSessions.bookkeeping(tracker, meters)),
        store,
        registry,
        meters,
        proxies);

    assertThat(activeGauge(meters)).isZero();

    SessionHandle handle =
        TestSessions.desktop(
            store,
            mock(Browser.class),
            CallerId.of("test-tenant", "alice"),
            BrowserType.CHROME,
            Duration.ofSeconds(60),
            Duration.ofSeconds(60));
    registry.acquirePermit();
    registry.register(handle);

    assertThat(activeGauge(meters)).isEqualTo(1.0);

    registry.remove(handle.id());

    assertThat(activeGauge(meters)).isZero();
  }

  @Test
  void keepsSessionUsedAfterItWasListed() {
    InMemorySessionStore backing = new InMemorySessionStore();
    SessionStore touchedLate = spy(backing);
    SessionRegistry registry = TestSessions.registry(props());
    BrowserSessionTracker tracker = mock(BrowserSessionTracker.class);
    SessionHandle handle =
        TestSessions.desktop(
            backing,
            mock(Browser.class),
            CallerId.of("test-tenant", "alice"),
            BrowserType.CHROME,
            Duration.ofSeconds(60),
            Duration.ofSeconds(600));
    registry.acquirePermit();
    registry.register(handle);
    // What was listed looks idle; by the time of the removal a command has touched it.
    SessionRecord current = TestSessions.record(backing, handle);
    doReturn(List.of(current.withLastUsedAt(current.lastUsedAt().minusSeconds(120))))
        .when(touchedLate)
        .listHeld();

    new SessionReaper(
            new SessionLifecycle(
                touchedLate,
                registry,
                TestSessions.bookkeeping(tracker, new SimpleMeterRegistry())),
            touchedLate,
            registry,
            new SimpleMeterRegistry(),
            proxies)
        .reap();

    assertThat(registry.find(handle.id())).isPresent();
    assertThat(handle.isClosed()).isFalse();
    verifyNoInteractions(tracker);
  }

  @Test
  void closesDriverWhoseRecordIsGone() {
    SessionRegistry registry = TestSessions.registry(props());
    BrowserSessionTracker tracker = mock(BrowserSessionTracker.class);
    Browser browser = mock(Browser.class);
    SessionHandle handle =
        TestSessions.desktop(
            store,
            browser,
            CallerId.of("test-tenant", "alice"),
            BrowserType.CHROME,
            Duration.ofSeconds(60),
            Duration.ofSeconds(60));
    registry.acquirePermit();
    registry.register(handle);
    store.close(handle.id());

    new SessionReaper(
            new SessionLifecycle(
                store, registry, TestSessions.bookkeeping(tracker, new SimpleMeterRegistry())),
            store,
            registry,
            new SimpleMeterRegistry(),
            proxies)
        .reap();

    verify(browser).close();
    assertThat(registry.snapshot()).isEmpty();
    assertThat(registry.availablePermits()).isEqualTo(registry.maxConcurrent());
    verifyNoInteractions(tracker);
  }

  @Test
  void keepsIdleSessionWhileItsCommandRuns() throws Exception {
    SessionRegistry registry = TestSessions.registry(props());
    BrowserSessionTracker tracker = mock(BrowserSessionTracker.class);
    SessionHandle handle = openIdle(registry, Duration.ofSeconds(60));
    SessionReaper reaper = reaper(registry, tracker, new SimpleMeterRegistry());

    handle.binding().commandStarted();
    reaper.reap();
    assertThat(registry.find(handle.id())).isPresent();

    handle.binding().commandFinished();
    reaper.reap();
    assertThat(registry.find(handle.id())).isEmpty();
  }

  @Test
  void commandUnderTheSessionLockHoldsOffIdleExpiry() {
    SessionRegistry registry = TestSessions.registry(props());
    SessionReaper reaper =
        reaper(registry, mock(BrowserSessionTracker.class), new SimpleMeterRegistry());
    SessionHandle handle = openShortIdle(registry);

    new SessionLocks(props(), store)
        .doWithLockVoid(
            handle,
            h -> {
              sleep();
              reaper.reap();
              assertThat(registry.find(h.id())).isPresent();
            });

    sleep();
    reaper.reap();
    assertThat(registry.find(handle.id())).isEmpty();
  }

  @Test
  void backgroundPollDoesNotHoldOffIdleExpiry() {
    SessionRegistry registry = TestSessions.registry(props());
    SessionReaper reaper =
        reaper(registry, mock(BrowserSessionTracker.class), new SimpleMeterRegistry());
    SessionHandle handle = openShortIdle(registry);
    sleep();

    new SessionLocks(props(), store)
        .tryDoWithLock(
            handle,
            h -> {
              reaper.reap();
              return true;
            });

    assertThat(registry.find(handle.id())).isEmpty();
  }

  // Long enough not to lapse between the command's touch and its work.
  private SessionHandle openShortIdle(SessionRegistry registry) {
    SessionHandle handle =
        TestSessions.desktop(
            store,
            mock(Browser.class),
            CallerId.of("test-tenant", "alice"),
            BrowserType.CHROME,
            Duration.ofMillis(500),
            Duration.ofSeconds(60));
    registry.acquirePermit();
    registry.register(handle);
    return handle;
  }

  private static void sleep() {
    try {
      Thread.sleep(600);
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  @Test
  void reapsPastTheAbsoluteLimitEvenWhileCommandRuns() throws Exception {
    SessionRegistry registry = TestSessions.registry(props());
    BrowserSessionTracker tracker = mock(BrowserSessionTracker.class);
    MeterRegistry meters = new SimpleMeterRegistry();
    SessionHandle handle = openIdle(registry, Duration.ofMillis(5));
    handle.binding().commandStarted();

    reaper(registry, tracker, meters).reap();

    verify(tracker).recordReap(handle.id(), ClosedReason.REAPED_ABSOLUTE);
    assertThat(reapedCount(meters, "absolute")).isEqualTo(1.0);
  }

  @Test
  void gridDeletesComeAfterEveryExpiredV1Session() throws Exception {
    SessionRegistry registry = TestSessions.registry(props());
    SessionRecord grid =
        SessionRecord.openOnGrid(
            CallerId.of("test-tenant", "alice"),
            new SessionTarget.Grid("wd-1", "CHROME"),
            Duration.ofMillis(1),
            Duration.ofSeconds(60));
    store.insert(grid);
    ManagedSession proxy = mock(ManagedSession.class);
    when(proxy.key()).thenReturn(SessionTarget.Grid.keyFor("wd-1"));
    registry.register(proxy);
    SessionHandle handle = openIdle(registry, Duration.ofSeconds(60));
    AtomicBoolean v1WasGone = new AtomicBoolean();
    when(proxies.expire(proxy, ExpiryReason.IDLE))
        .thenAnswer(
            call -> {
              v1WasGone.set(registry.find(handle.id()).isEmpty());
              return false;
            });

    reaper(registry, mock(BrowserSessionTracker.class), new SimpleMeterRegistry()).reap();

    verify(proxies).expire(proxy, ExpiryReason.IDLE);
    assertThat(v1WasGone).isTrue();
  }

  private SessionHandle openIdle(SessionRegistry registry, Duration absoluteTtl)
      throws InterruptedException {
    SessionHandle handle =
        TestSessions.desktop(
            store,
            mock(Browser.class),
            CallerId.of("test-tenant", "alice"),
            BrowserType.CHROME,
            Duration.ofMillis(1),
            absoluteTtl);
    registry.acquirePermit();
    registry.register(handle);
    Thread.sleep(10);
    return handle;
  }

  private SessionReaper reaper(
      SessionRegistry registry, BrowserSessionTracker tracker, MeterRegistry meters) {
    return new SessionReaper(
        new SessionLifecycle(store, registry, TestSessions.bookkeeping(tracker, meters)),
        store,
        registry,
        meters,
        proxies);
  }

  private static double reapedCount(MeterRegistry meters, String reason) {
    return meters.counter("browserservice.sessions.reaped", "reason", reason).count();
  }

  private static double activeGauge(MeterRegistry meters) {
    return meters.get("browserservice.sessions.active").tag("kind", "v1").gauge().value();
  }

  private static EngineProperties props() {
    return new EngineProperties(
        new EngineProperties.SessionProps(10, 60, 5, 1000),
        new EngineProperties.SeleniumProps("", 0, 0),
        new EngineProperties.AppiumProps("", 0, 0),
        new EngineProperties.BrowserStackProps(
            false, "", "", "", "", "", "", "", "", "", "", "", false, false, false, 30000, 180000),
        new EngineProperties.WebSocketProps(
            32, 300, 64, 10000, true, 250, true, 1000, true, 2000, 16777216),
        new EngineProperties.SecurityProps(java.util.List.of()));
  }
}
