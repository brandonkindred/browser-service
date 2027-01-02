package io.browserservice.api.webdriver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.looksee.browser.config.SeleniumCredentials;
import io.browserservice.api.audit.SessionAudit;
import io.browserservice.api.audit.SessionEndedAuditListener;
import io.browserservice.api.audit.WebDriverAudit;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.error.SessionForbiddenException;
import io.browserservice.api.error.SessionNotFoundException;
import io.browserservice.api.gateway.CommandGateway;
import io.browserservice.api.gateway.CommandRateLimit;
import io.browserservice.api.persistence.BrowserSessionEntity.ClosedReason;
import io.browserservice.api.persistence.BrowserSessionTracker;
import io.browserservice.api.persistence.SessionEndedRowListener;
import io.browserservice.api.security.NavigationPolicy;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.GridPool;
import io.browserservice.api.session.InMemorySessionStore;
import io.browserservice.api.session.ReapedSessionCounter;
import io.browserservice.api.session.SessionEnded;
import io.browserservice.api.session.SessionEvents;
import io.browserservice.api.session.SessionKind;
import io.browserservice.api.session.SessionLifecycle;
import io.browserservice.api.session.SessionLookup;
import io.browserservice.api.session.SessionReaper;
import io.browserservice.api.session.SessionRecord;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.SessionStore;
import io.browserservice.api.session.SessionTarget;
import io.browserservice.api.session.TestSessions;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.quarkus.scheduler.Scheduled;
import jakarta.ws.rs.container.ContainerRequestContext;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** Proxy sessions in the shared registry, and the audit events written for them. */
class WebDriverProxyRegistryTest {

  private final SessionStore store = new InMemorySessionStore();

  private static final CallerId ALICE = CallerId.of("test-tenant", "alice");
  private static final CallerId BOB = CallerId.of("test-tenant", "bob");
  private static final int PERMITS = 10;
  private static final byte[] CAPS =
      "{\"capabilities\":{\"alwaysMatch\":{\"browserName\":\"chrome\"}}}"
          .getBytes(StandardCharsets.UTF_8);

  private final List<String> events = new CopyOnWriteArrayList<>();
  private final List<SessionEnded> ended = new CopyOnWriteArrayList<>();
  private final ContainerRequestContext request = mock(ContainerRequestContext.class);
  private WebDriverProxyLeaseTest.Replica replica;
  private EngineProperties props;
  private SessionRegistry registry;
  private SimpleMeterRegistry meters;
  private BrowserSessionTracker tracker;
  private WebDriverProxyService service;
  private WebDriverProxyResource resource;

  @BeforeEach
  void setUp() throws IOException {
    replica = new WebDriverProxyLeaseTest.Replica();
    // An idle TTL of zero lets each sweep treat every session as idle.
    start(0, 60);
  }

  private void start(int idleTtlSeconds, int absoluteTtlSeconds) {
    events.clear();
    ended.clear();
    props =
        new EngineProperties(
            new EngineProperties.SessionProps(idleTtlSeconds, absoluteTtlSeconds, PERMITS, 1000),
            new EngineProperties.SeleniumProps(replica.url(), 5000, 10000),
            null,
            null,
            null,
            null);
    SessionAudit audit = mock(SessionAudit.class);
    doAnswer(
            call -> {
              // type action outcome caller session reason
              events.add(
                  Arrays.stream(new int[] {0, 1, 2, 3, 4, 6})
                      .mapToObj(i -> String.valueOf((Object) call.getArgument(i)))
                      .collect(Collectors.joining(" ")));
              return null;
            })
        .when(audit)
        .record(any(), any(), any(), any(), any(), any(), any());
    tracker = mock(BrowserSessionTracker.class);
    meters = new SimpleMeterRegistry();
    registry = TestSessions.registry(props);
    service =
        new WebDriverProxyService(
            props,
            registry,
            TestSessions.gridLauncher(
                props, registry, new GridPool(props, PERMITS, new SimpleMeterRegistry())),
            mock(NavigationPolicy.class),
            SeleniumCredentials.none(),
            new SessionEvents(
                List.of(
                    ended::add,
                    new SessionEndedAuditListener(audit),
                    new SessionEndedRowListener(tracker),
                    new ReapedSessionCounter(meters))),
            new SessionLifecycle(store, registry, TestSessions.noEvents()));

    service.tracker = tracker;
    resource = new WebDriverProxyResource();
    resource.proxyService = service;
    resource.commands =
        new WebDriverCommandRunner(
            service, audit, new WebDriverAudit(), new CommandGateway(mock(CommandRateLimit.class)));
    resource.requestContext = request;
    actAs(ALICE);
  }

  @AfterEach
  void tearDown() {
    replica.stop();
  }

  private void actAs(CallerId caller) {
    when(request.getProperty(anyString())).thenReturn(caller);
  }

  private String create() {
    byte[] body = (byte[]) resource.createSession(CAPS).getEntity();
    return WebDriverProxyService.extractSessionId(body);
  }

  private int delete(String id) {
    return resource.deleteSession(id).getStatus();
  }

  private void sweep() {
    try {
      Thread.sleep(5);
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
    TestReapers.reaper(store, registry, service).reap();
  }

  private String created(String id) {
    return "CREATE wd.session.create SUCCESS " + ALICE + " " + id + " null";
  }

  private String closed(String action, String id) {
    return "CLOSE " + action + " SUCCESS " + ALICE + " " + id + " null";
  }

  private String expired(String id, String reason) {
    return "CLOSE wd.session.expire SUCCESS " + ALICE + " " + id + " " + reason;
  }

  private void assertNothingHeld() {
    assertThat(registry.snapshotAll()).isEmpty();
    assertThat(registry.availablePermits()).isEqualTo(PERMITS);
  }

  @Test
  void proxyServiceSchedulesNothing() {
    assertThat(WebDriverProxyService.class.getDeclaredMethods())
        .noneMatch(method -> method.isAnnotationPresent(Scheduled.class));
  }

  @Test
  void proxyServiceHoldsNoSessionMap() {
    assertThat(WebDriverProxyService.class.getDeclaredFields())
        .noneMatch(field -> Map.class.isAssignableFrom(field.getType()));
  }

  @Test
  void sessionsAreHeldInTheRegistryAndOwnedByTheirCreator() {
    String id = create();

    assertThat(registry.snapshotAll()).singleElement().isInstanceOf(WebDriverSession.class);
    assertThat(record(id).orElseThrow().owner()).isEqualTo(ALICE);
    assertThat(service.findSession(id)).isPresent();
    assertThatThrownBy(() -> service.forward("GET", id, "url", null, BOB))
        .isInstanceOf(SessionForbiddenException.class);
    actAs(BOB);
    assertThatThrownBy(() -> delete(id)).isInstanceOf(SessionForbiddenException.class);
    assertThat(replica.deletes).hasValue(0);
    assertThat(events)
        .containsExactly(
            created(id),
            "CLOSE wd.session.close DENIED " + BOB + " " + id + " SessionForbiddenException");
  }

  @Test
  void proxySessionsAreInvisibleToV1ButExpiredByTheSameReaper() {
    create();
    assertThat(registry.snapshot()).isEmpty();
    assertThat(registry.size()).isZero();

    reap(meters);

    assertThat(reapedCount(meters, "idle")).isEqualTo(1);
    assertNothingHeld();
  }

  @Test
  void idleSessionIsKeptWhileItsCommandRuns() throws Exception {
    final String id = create();

    reapDuringCommand(id);

    assertThat(replica.deletes).hasValue(0);
    assertThat(service.findSession(id)).isPresent();
    sweep();
    assertThat(replica.deletes).hasValue(1);
  }

  @Test
  void absoluteLimitClosesSessionEvenWhileItsCommandRuns() throws Exception {
    start(60, 1);
    final String id = create();

    SimpleMeterRegistry meters = reapDuringCommand(id);

    assertThat(replica.deletes).hasValue(1);
    assertThat(reapedCount(meters, "absolute")).isEqualTo(1);
    assertThat(events).contains(expired(id, "absolute"));
  }

  // Sweeps while a command waits for its answer. With a one-second limit, waits it out first.
  private SimpleMeterRegistry reapDuringCommand(String id) throws Exception {
    CountDownLatch arrived = new CountDownLatch(1);
    CountDownLatch answer = new CountDownLatch(1);
    replica.onCommand =
        () -> {
          arrived.countDown();
          await(answer);
        };
    try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
      final Future<?> command =
          executor.submit(() -> service.forward("GET", id, "url", null, ALICE));
      await(arrived);
      Thread.sleep(props.session().absoluteTtlSeconds() == 1 ? 1100 : 5);
      reap(meters);
      answer.countDown();
      command.get(10, TimeUnit.SECONDS);
    }
    return meters;
  }

  private void reap(SimpleMeterRegistry meters) {
    new SessionReaper(
            new SessionLifecycle(store, registry, TestSessions.bookkeeping(tracker, meters)),
            store,
            registry,
            meters,
            service)
        .reap();
  }

  private static double reapedCount(SimpleMeterRegistry meters, String reason) {
    return meters.counter("browserservice.sessions.reaped", "reason", reason).count();
  }

  @Test
  void activeSessionIsClosedAtTheAbsoluteLimit() throws InterruptedException {
    start(60, 1);
    String id = create();
    service.forward("GET", id, "url", null, ALICE);
    sweep();
    assertThat(service.findSession(id)).isPresent();

    Thread.sleep(1100);
    assertThatThrownBy(() -> service.forward("GET", id, "url", null, ALICE))
        .isInstanceOf(SessionNotFoundException.class);
    sweep();

    assertThat(replica.deletes).hasValue(1);
    assertThat(events).containsExactly(created(id), expired(id, "absolute"));
    assertNothingHeld();
    assertThatThrownBy(() -> service.forward("GET", id, "url", null, ALICE))
        .isInstanceOf(SessionNotFoundException.class);
  }

  private Optional<SessionRecord> record(String id) {
    return store.lookup(rowId(id)).found();
  }

  @Test
  void theStoreFollowsTheSessionFromOpenToClose() throws InterruptedException {
    start(60, 600);
    String id = create();
    SessionRecord opened = record(id).orElseThrow();
    assertThat(opened.kind()).isEqualTo(SessionKind.WD_HUB);
    assertThat(opened.owner()).isEqualTo(ALICE);
    assertThat(opened.target()).isEqualTo(new SessionTarget.Grid(id, "FIREFOX"));

    Thread.sleep(5);
    service.forward("GET", id, "url", null, ALICE);
    assertThat(record(id).orElseThrow().lastUsedAt()).isAfter(opened.lastUsedAt());

    delete(id);
    assertThat(store.lookup(rowId(id))).isInstanceOf(SessionLookup.Missing.class);
  }

  @Test
  void theRecordStaysWhileTheGridDeleteIsUnconfirmed() {
    String id = create();
    replica.deleteStatus = 500;

    reap(meters);
    assertThat(record(id)).isPresent();

    replica.deleteStatus = 200;
    reap(meters);
    reap(meters);

    // Expired by the proxy's loop alone, and not remembered for /v1 to answer with.
    assertThat(store.lookup(rowId(id))).isInstanceOf(SessionLookup.Missing.class);
    assertThat(events).containsExactly(created(id), expired(id, "idle"));
    assertThat(reapedCount(meters, "idle")).isEqualTo(1);
    assertNothingHeld();
  }

  @Test
  void expiresAtTheEarlierOfTheTwoLimits() {
    start(60, 1);

    SessionRecord session = record(create()).orElseThrow();

    assertThat(session.expiresAt()).isEqualTo(session.createdAt().plusSeconds(1));
  }

  private static UUID rowId(String id) {
    return UUID.nameUUIDFromBytes(id.getBytes(StandardCharsets.UTF_8));
  }

  @Test
  void clientCloseIsRecordedOnTheRowOpenedAtCreate() {
    String id = create();
    ArgumentCaptor<SessionRecord> row = ArgumentCaptor.forClass(SessionRecord.class);
    verify(tracker).recordCreate(row.capture());
    assertThat(row.getValue().id()).isEqualTo(rowId(id));
    assertThat(row.getValue().target()).isEqualTo(new SessionTarget.Grid(id, "FIREFOX"));

    delete(id);
    sweep();

    verify(tracker).recordClientClose(rowId(id));
    verifyNoMoreInteractions(tracker);
  }

  @Test
  void expiryIsRecordedWithTheLimitThatPassed() throws InterruptedException {
    String idle = create();
    sweep();
    verify(tracker).recordReap(rowId(idle), ClosedReason.REAPED_IDLE);

    start(60, 1);
    String old = create();
    Thread.sleep(1100);
    sweep();
    verify(tracker).recordReap(rowId(old), ClosedReason.REAPED_ABSOLUTE);
  }

  @Test
  void databaseErrorFailsNoProxyRequest() {
    IllegalStateException down = new IllegalStateException("database down");
    doThrow(down).when(tracker).recordCreate(any());
    doThrow(down).when(tracker).recordClientClose(any());

    String id = create();

    assertThat(service.forward("GET", id, "url", null, ALICE).statusCode()).isEqualTo(200);
    assertThat(delete(id)).isEqualTo(200);
    assertNothingHeld();
  }

  @Test
  void activeGaugeCountsBothKindsByKindOnly() {
    new SessionReaper(
        new SessionLifecycle(store, registry, TestSessions.noEvents()),
        store,
        registry,
        meters,
        service);
    final String id = create();
    create();

    assertThat(active(meters, "wd_hub")).isEqualTo(2);
    assertThat(active(meters, "v1")).isZero();
    delete(id);
    assertThat(active(meters, "wd_hub")).isEqualTo(1);
    assertThat(meters.find("browserservice.sessions.active").gauges())
        .allSatisfy(
            gauge ->
                assertThat(gauge.getId().getTags()).extracting(Tag::getKey).containsOnly("kind"));
  }

  private static double active(SimpleMeterRegistry meters, String kind) {
    return meters.get("browserservice.sessions.active").tag("kind", kind).gauge().value();
  }

  @Test
  void deleteIsAuditedOnce() {
    String id = create();

    delete(id);
    assertThatThrownBy(() -> delete(id)).isInstanceOf(SessionNotFoundException.class);
    sweep();

    assertThat(events)
        .containsExactly(
            created(id),
            closed("wd.session.close", id),
            "CLOSE wd.session.close FAILURE " + ALICE + " " + id + " SessionNotFoundException");
    assertNothingHeld();
  }

  @Test
  void lostBrowserIsRecordedAsClose() {
    String id = create();
    replica.deleteStatus = 404;

    delete(id);

    assertThat(events)
        .containsExactly(
            created(id), "CLOSE wd.session.close SUCCESS " + ALICE + " " + id + " http_404");
    assertNothingHeld();
  }

  @Test
  void expiryIsAuditedOnceAfterFailedAttempts() {
    final String id = create();
    replica.deleteStatus = 500;
    sweep();
    sweep();

    assertThat(events).containsExactly(created(id));
    assertThat(service.findSession(id)).isPresent();

    replica.deleteStatus = 200;
    sweep();
    sweep();

    assertThat(events).containsExactly(created(id), expired(id, "idle"));
    assertNothingHeld();
  }

  @Test
  void overlappingDeletesAreAuditedOnce() throws Exception {
    String id = create();
    CountDownLatch bothArrived = new CountDownLatch(2);
    replica.onDelete =
        () -> {
          bothArrived.countDown();
          await(bothArrived);
        };

    try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
      List<Future<Integer>> deletes =
          List.of(executor.submit(() -> delete(id)), executor.submit(() -> delete(id)));
      for (Future<Integer> delete : deletes) {
        assertThat(delete.get(10, TimeUnit.SECONDS)).isEqualTo(200);
      }
    }

    assertThat(events).containsExactly(created(id), closed("wd.session.close", id));
    assertNothingHeld();
  }

  @Test
  void deleteThatOvertakesTheReaperIsAuditedAsTheClientsClose() throws Exception {
    String id = create();

    race(id, true);

    assertThat(events).containsExactly(created(id), closed("wd.session.close", id));
    assertNothingHeld();
  }

  @Test
  void reaperThatOvertakesDeleteIsAuditedAsExpiry() throws Exception {
    String id = create();

    race(id, false);

    assertThat(events).containsExactly(created(id), expired(id, "idle"));
    assertNothingHeld();
  }

  // Both DELETEs reach the grid, the client's first; then they are answered in the given order.
  private void race(String id, boolean clientAnsweredFirst) throws Exception {
    CountDownLatch clientArrived = new CountDownLatch(1);
    CountDownLatch reaperArrived = new CountDownLatch(1);
    CountDownLatch answerClient = new CountDownLatch(1);
    CountDownLatch answerReaper = new CountDownLatch(1);
    AtomicInteger calls = new AtomicInteger();
    replica.onDelete =
        () -> {
          boolean client = calls.incrementAndGet() == 1;
          (client ? clientArrived : reaperArrived).countDown();
          await(client ? answerClient : answerReaper);
        };

    try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
      final Future<?> client = executor.submit(() -> delete(id));
      await(clientArrived);
      final Future<?> reaper = executor.submit(this::sweep);
      await(reaperArrived);

      (clientAnsweredFirst ? answerClient : answerReaper).countDown();
      (clientAnsweredFirst ? client : reaper).get(10, TimeUnit.SECONDS);
      (clientAnsweredFirst ? answerReaper : answerClient).countDown();
      client.get(10, TimeUnit.SECONDS);
      reaper.get(10, TimeUnit.SECONDS);
    }
  }

  @Test
  void sessionBeingReapedTakesNoCommandsAndNoSecondReaper() throws Exception {
    String id = create();
    CountDownLatch arrived = new CountDownLatch(1);
    CountDownLatch answer = new CountDownLatch(1);
    replica.deleteStatus = 500;
    replica.onDelete =
        () -> {
          arrived.countDown();
          await(answer);
        };

    try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
      final Future<?> reaper = executor.submit(this::sweep);
      await(arrived);

      assertThatThrownBy(() -> service.forward("GET", id, "url", null, ALICE))
          .isInstanceOf(SessionNotFoundException.class);
      assertThatThrownBy(() -> service.forward("DELETE", id, null, null, ALICE))
          .isInstanceOf(SessionNotFoundException.class);
      sweep();
      assertThat(replica.deletes).hasValue(1);
      // Still open as far as the caps are concerned.
      assertThat(registry.availablePermits()).isEqualTo(PERMITS - 1);

      answer.countDown();
      reaper.get(10, TimeUnit.SECONDS);
    }

    assertThat(service.forward("GET", id, "url", null, ALICE).statusCode()).isEqualTo(200);
  }

  private static void await(CountDownLatch latch) {
    try {
      assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  private void assertEndedOnce(String id, SessionEnded.Reason reason) {
    assertThat(ended)
        .singleElement()
        .satisfies(
            event -> {
              assertThat(event.kind()).isEqualTo(SessionKind.WD_HUB);
              assertThat(event.id()).isEqualTo(rowId(id));
              assertThat(event.session().sessionId()).isEqualTo(id);
              assertThat(event.session().owner()).isEqualTo(ALICE);
              assertThat(event.reason()).isEqualTo(reason);
            });
  }

  @Test
  void clientQuitPublishesOneEvent() {
    String id = create();

    delete(id);
    sweep();

    assertEndedOnce(id, SessionEnded.Reason.CLIENT_CLOSED);
  }

  @Test
  void idleExpiryPublishesOneEvent() {
    String id = create();

    sweep();
    sweep();

    assertEndedOnce(id, SessionEnded.Reason.IDLE);
  }

  @Test
  void absoluteExpiryPublishesOneEvent() throws InterruptedException {
    start(60, 1);
    String id = create();
    Thread.sleep(1100);

    sweep();

    assertEndedOnce(id, SessionEnded.Reason.ABSOLUTE);
  }

  @Test
  void unconfirmedDeletePublishesNothing() {
    String id = create();
    replica.deleteStatus = 500;

    delete(id);
    sweep();
    assertThat(ended).isEmpty();

    replica.deleteStatus = 200;
    sweep();
    assertEndedOnce(id, SessionEnded.Reason.IDLE);
  }

  // The reaper's delete is still in flight when the client's quit is confirmed.
  @Test
  void clientQuitThatRacesTheReaperPublishesOneEvent() throws Exception {
    String id = create();
    CountDownLatch reaping = new CountDownLatch(1);
    CountDownLatch answer = new CountDownLatch(1);
    AtomicBoolean first = new AtomicBoolean(true);
    replica.onDelete =
        () -> {
          if (first.getAndSet(false)) {
            reaping.countDown();
            await(answer);
          }
        };

    try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
      final Future<?> reaper = executor.submit(this::sweep);
      await(reaping);
      // The resource hides a claimed session, so this goes to the session that was found before.
      WebDriverSession session = (WebDriverSession) registry.snapshotAll().get(0);
      registry.unclaim(session);
      delete(id);
      answer.countDown();
      reaper.get(10, TimeUnit.SECONDS);
    }

    assertEndedOnce(id, SessionEnded.Reason.CLIENT_CLOSED);
  }
}
