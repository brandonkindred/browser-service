package io.browserservice.api.webdriver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.looksee.browser.config.SeleniumCredentials;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.error.GridExhaustedException;
import io.browserservice.api.error.SessionNotFoundException;
import io.browserservice.api.error.UpstreamUnavailableException;
import io.browserservice.api.security.NavigationPolicy;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.GridPool;
import io.browserservice.api.session.InMemorySessionStore;
import io.browserservice.api.session.SessionLifecycle;
import io.browserservice.api.session.SessionRegistry;
import io.browserservice.api.session.SessionStore;
import io.browserservice.api.session.TestSessions;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** How proxy sessions take and give back replica leases, against two fake replicas. */
class WebDriverProxyLeaseTest {

  private final SessionStore store = new InMemorySessionStore();

  private static final CallerId ALICE = CallerId.of("test-tenant", "alice");
  private static final int PERMITS = 10;
  private static final byte[] CAPS =
      "{\"capabilities\":{\"alwaysMatch\":{\"browserName\":\"chrome\"}}}"
          .getBytes(StandardCharsets.UTF_8);

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private Replica first;
  private Replica second;
  private GridPool pool;
  private SessionRegistry registry;
  private WebDriverProxyService service;

  @BeforeEach
  void setUp() throws IOException {
    first = new Replica();
    second = new Replica();
    start(first.url() + "," + second.url());
  }

  @AfterEach
  void tearDown() {
    first.stop();
    second.stop();
  }

  // An idle TTL of zero lets each sweep treat every session as idle.
  private void start(String urls) {
    EngineProperties props =
        new EngineProperties(
            new EngineProperties.SessionProps(0, 60, PERMITS, 1000),
            new EngineProperties.SeleniumProps(urls, 5000, 10000),
            null,
            null,
            null,
            null);
    pool = new GridPool(props, 1, meters);
    registry = TestSessions.registry(props);
    service =
        new WebDriverProxyService(
            props,
            registry,
            TestSessions.gridLauncher(props, registry, pool),
            org.mockito.Mockito.mock(NavigationPolicy.class),
            SeleniumCredentials.none(),
            TestSessions.noEvents(),
            new SessionLifecycle(store, registry, TestSessions.noEvents()));
  }

  private String create() {
    ProxyResponse response = service.createSession(CAPS, ALICE);
    return WebDriverProxyService.extractSessionId(response.body());
  }

  private ProxyResponse delete(String sessionId) {
    return service.forward("DELETE", sessionId, null, null, ALICE);
  }

  private void sweep() throws InterruptedException {
    Thread.sleep(5);
    TestReapers.reaper(store, registry, service).reap();
  }

  private int leases() {
    return (int)
        meters.get("bs_grid_leases_in_use").gauges().stream().mapToDouble(Gauge::value).sum();
  }

  private int permits() {
    return PERMITS - registry.availablePermits();
  }

  private void assertHeld(int count) {
    assertThat(leases()).isEqualTo(count);
    assertThat(permits()).isEqualTo(count);
  }

  private Replica replicaOf(String sessionId) {
    String url = service.findSession(sessionId).orElseThrow().gridUrl();
    return url.equals(first.url()) ? first : second;
  }

  // /v1 does not lease on this branch (#242), so its side takes its lease from the pool directly.
  @Test
  void proxyAndV1SessionsGetDistinctReplicas() {
    GridPool.Lease v1 = pool.acquire();

    String proxy = create();

    assertThat(replicaOf(proxy).url()).isNotEqualTo(v1.url());
    assertThat(replicaOf(proxy).creates).hasValue(1);
    assertThatThrownBy(pool::acquire).isInstanceOf(GridExhaustedException.class);

    delete(proxy);
    v1.release();
    String next = create();
    GridPool.Lease later = pool.acquire();

    assertThat(later.url()).isNotEqualTo(replicaOf(next).url());
  }

  @Test
  void fullPoolFailsTheCreateWithoutCallingAnyReplica() {
    create();
    create();

    assertThatThrownBy(this::create).isInstanceOf(GridExhaustedException.class);

    assertThat(first.creates.get() + second.creates.get()).isEqualTo(2);
    assertHeld(2);
    assertThat(service.forwardStatus().statusCode()).isEqualTo(200);
  }

  @Test
  void deleteReleasesTheLeaseOnce() {
    final String kept = create();
    String closed = create();

    delete(closed);
    service.removeSession(closed);

    assertHeld(1);
    assertThatThrownBy(() -> delete(closed)).isInstanceOf(SessionNotFoundException.class);
    service.removeSession(kept);
    assertHeld(0);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "500 | {\"value\":{\"error\":\"session not created\"}}",
        "429 | {}",
        "200 | {\"value\":{}}",
        "200 | not json"
      })
  void failedCreateReleasesTheLease(int status, String body) {
    first.createStatus = status;
    first.createBody = body;

    try {
      assertThat(service.createSession(CAPS, ALICE).statusCode()).isEqualTo(status);
    } catch (UpstreamUnavailableException e) {
      assertThat(status).isEqualTo(200);
    }

    assertThat(first.creates).hasValue(1);
    assertHeld(0);
  }

  @Test
  void unreachableReplicaReleasesTheLease() {
    first.stop();

    assertThatThrownBy(this::create).isInstanceOf(UpstreamUnavailableException.class);

    assertHeld(0);
  }

  @ParameterizedTest
  @ValueSource(ints = {401, 403, 408, 429, 500, 503})
  void unconfirmedDeleteKeepsTheLeaseUntilItsRetrySucceeds(int status) throws InterruptedException {
    String id = create();
    Replica replica = replicaOf(id);
    replica.deleteStatus = status;

    assertThat(delete(id).statusCode()).isEqualTo(status);
    assertHeld(1);
    sweep();
    assertHeld(1);

    replica.deleteStatus = 200;
    sweep();

    assertHeld(0);
    assertThat(replica.deletes).hasValue(3);
  }

  @Test
  void unreachableReplicaKeepsTheLease() throws InterruptedException {
    String id = create();
    replicaOf(id).stop();

    assertThatThrownBy(() -> delete(id)).isInstanceOf(UpstreamUnavailableException.class);
    sweep();

    assertHeld(1);
    assertThat(service.findSession(id)).isPresent();
  }

  @ParameterizedTest
  @ValueSource(ints = {200, 404})
  void expiryReleasesTheLease(int status) throws InterruptedException {
    String id = create();
    replicaOf(id).deleteStatus = status;

    sweep();
    sweep();

    assertHeld(0);
    assertThat(service.findSession(id)).isEmpty();
  }

  // The session ID makes the delete URL invalid, which is not an UpstreamUnavailableException.
  @Test
  void unexpectedReapFailureKeepsTheSessionForRetry() throws InterruptedException {
    first.sessionId = "not a uri";
    create();

    sweep();

    assertHeld(1);
    assertThat(service.findSession("not a uri")).isPresent();
  }

  @Test
  void concurrentDeletesReleaseOnce() throws Exception {
    create();
    String id = create();
    Replica replica = replicaOf(id);
    CyclicBarrier bothInFlight = new CyclicBarrier(2);
    replica.onDelete = () -> await(bothInFlight);

    try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
      List<Future<ProxyResponse>> deletes =
          List.of(executor.submit(() -> delete(id)), executor.submit(() -> delete(id)));
      for (Future<ProxyResponse> delete : deletes) {
        assertThat(delete.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
      }
    }

    assertHeld(1);
  }

  @Test
  void deleteThatOvertakesTheReaperReleasesOnce() throws Exception {
    create();
    String id = create();
    Replica replica = replicaOf(id);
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
    // The reaper also sweeps the other session, so fail its delete to keep it.
    Replica other = replica == first ? second : first;
    other.deleteStatus = 500;

    try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
      final Future<ProxyResponse> client = executor.submit(() -> delete(id));
      await(clientArrived);
      final Future<?> reaper =
          executor.submit(
              () -> {
                sweep();
                return null;
              });
      await(reaperArrived);

      answerClient.countDown();
      client.get(10, TimeUnit.SECONDS);
      // The browser is gone, so its replica is free although the reaper still holds the session.
      assertThat(leases()).isEqualTo(1);
      replica.deleteStatus = 500;
      answerReaper.countDown();
      reaper.get(10, TimeUnit.SECONDS);
    }
    // The confirmed delete closed the session, and the failed reap did not bring it back.
    assertHeld(1);
    assertThat(service.findSession(id)).isEmpty();

    replica.onDelete = () -> {};
    replica.deleteStatus = 404;
    sweep();

    assertHeld(1);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "GET    | url    | 404 | {\"value\":{\"error\":\"invalid session id\"}}",
        "DELETE | window | 200 | {\"value\":[]}"
      })
  void endedBrowserFreesItsReplica(String method, String path, int status, String body) {
    String id = create();
    Replica replica = replicaOf(id);
    replica.commandStatus = status;
    replica.commandBody = body;

    service.forward(method, id, path, null, ALICE);

    assertThat(leases()).isZero();
    // Still tracked, so the client's quit reaches the grid.
    assertThat(permits()).isEqualTo(1);
    create();
    delete(id);
    assertHeld(1);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "GET    | element/x/text | 404 | {\"value\":{\"error\":\"no such element\"}}",
        "GET    | url            | 404 | not json",
        "DELETE | window         | 200 | {\"value\":[\"other\"]}",
        "DELETE | cookie         | 200 | {\"value\":[]}"
      })
  void otherCommandResponsesKeepTheLease(String method, String path, int status, String body) {
    String id = create();
    Replica replica = replicaOf(id);
    replica.commandStatus = status;
    replica.commandBody = body;

    service.forward(method, id, path, null, ALICE);

    assertHeld(1);
  }

  private static void await(CountDownLatch latch) {
    try {
      assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void await(CyclicBarrier barrier) {
    try {
      barrier.await(10, TimeUnit.SECONDS);
    } catch (InterruptedException | BrokenBarrierException | TimeoutException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Just enough of a Selenium replica to create, command and delete sessions. */
  static final class Replica {

    private final HttpServer server;
    private final ExecutorService threads = Executors.newCachedThreadPool();
    private final AtomicInteger creates = new AtomicInteger();
    final AtomicInteger deletes = new AtomicInteger();
    // "METHOD path body" of every command other than create, delete and status.
    final List<String> commands = new CopyOnWriteArrayList<>();
    private volatile String sessionId;
    private volatile int createStatus = 200;
    private volatile String createBody;
    volatile int deleteStatus = 200;
    volatile int commandStatus = 200;
    private volatile String commandBody = "{\"value\":null}";
    volatile Runnable onDelete = () -> {};
    volatile Runnable onCommand = () -> {};

    Replica() throws IOException {
      server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
      server.setExecutor(threads);
      server.createContext("/", this::handle);
      server.start();
    }

    String url() {
      return "http://localhost:" + server.getAddress().getPort();
    }

    void stop() {
      server.stop(0);
      threads.shutdownNow();
    }

    private void handle(HttpExchange exchange) throws IOException {
      String method = exchange.getRequestMethod();
      String path = exchange.getRequestURI().getPath();
      if ("POST".equals(method) && "/session".equals(path)) {
        creates.incrementAndGet();
        String id = sessionId == null ? UUID.randomUUID().toString() : sessionId;
        String body =
            "{\"value\":{\"sessionId\":\""
                + id
                + "\",\"capabilities\":{\"browserName\":\"firefox\"}}}";
        reply(exchange, createStatus, createBody == null ? body : createBody);
      } else if ("DELETE".equals(method) && path.split("/").length == 3) {
        deletes.incrementAndGet();
        onDelete.run();
        reply(exchange, deleteStatus, "{\"value\":null}");
      } else if ("/status".equals(path)) {
        reply(exchange, 200, "{\"value\":{\"ready\":true}}");
      } else {
        String sent = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        commands.add(method + " " + path + " " + sent);
        onCommand.run();
        reply(exchange, commandStatus, commandBody);
      }
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException {
      byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(status, bytes.length);
      try (OutputStream out = exchange.getResponseBody()) {
        out.write(bytes);
      }
    }
  }
}
