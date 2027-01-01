package io.browserservice.api.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.browserservice.api.session.CallerId;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

class RedisSharedBucketsTest {

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

  private RedisSharedBuckets store(String url) {
    return new RedisSharedBuckets(Optional.ofNullable(url), Optional.empty(), meters);
  }

  @Test
  void answersUnavailableWhenRedisIsNotConfigured() {
    assertEquals(
        OptionalLong.empty(),
        store(null).tryConsume(RateLimitSurface.REST, CallerId.of("a", "b"), 100, 20));
  }

  @Test
  void answersUnavailableAndCountsOneErrorWhenRedisIsDown() {
    RedisSharedBuckets down = store("redis://127.0.0.1:1");
    for (int i = 0; i < 3; i++) {
      assertEquals(
          OptionalLong.empty(),
          down.tryConsume(RateLimitSurface.REST, CallerId.of("a", "b"), 100, 20));
    }
    assertEquals(1.0, meters.counter(RedisSharedBuckets.ERROR_COUNTER).count());
  }

  @Test
  @EnabledIfEnvironmentVariable(named = "REDIS_TEST_URL", matches = ".+")
  void twoPodsDrawFromOneBucket() {
    String url = System.getenv("REDIS_TEST_URL");
    RedisSharedBuckets first = store(url);
    RedisSharedBuckets second = store(url);
    CallerId caller = CallerId.of("acme", UUID.randomUUID().toString());

    assertEquals(OptionalLong.of(0), first.tryConsume(RateLimitSurface.REST, caller, 1, 2));
    assertEquals(OptionalLong.of(0), second.tryConsume(RateLimitSurface.REST, caller, 1, 2));
    assertTrue(first.tryConsume(RateLimitSurface.REST, caller, 1, 2).orElseThrow() > 0);
    assertTrue(second.tryConsume(RateLimitSurface.REST, caller, 1, 2).orElseThrow() > 0);

    first.close();
    second.close();
  }

  @Test
  @EnabledIfEnvironmentVariable(named = "REDIS_TEST_URL", matches = ".+")
  void equalLimitsStillMeanSeparateBuckets() {
    RedisSharedBuckets store = store(System.getenv("REDIS_TEST_URL"));
    CallerId caller = CallerId.of("acme", UUID.randomUUID().toString());
    assertEquals(OptionalLong.of(0), store.tryConsume(RateLimitSurface.REST, caller, 1, 1));

    assertEquals(OptionalLong.of(0), store.tryConsume(RateLimitSurface.WEB_SOCKET, caller, 1, 1));

    store.close();
  }

  @Test
  @EnabledIfEnvironmentVariable(named = "REDIS_TEST_URL", matches = ".+")
  void changedLimitsApplyToCallersWithLiveBuckets() {
    RedisSharedBuckets store = store(System.getenv("REDIS_TEST_URL"));
    CallerId caller = CallerId.of("acme", UUID.randomUUID().toString());
    assertEquals(OptionalLong.of(0), store.tryConsume(RateLimitSurface.REST, caller, 1, 1));
    assertTrue(store.tryConsume(RateLimitSurface.REST, caller, 1, 1).orElseThrow() > 0);

    assertEquals(OptionalLong.of(0), store.tryConsume(RateLimitSurface.REST, caller, 1, 5));

    store.close();
  }

  @Test
  void concurrentRequestsDoNotQueueBehindAnUnresponsiveRedis() throws Exception {
    AtomicInteger connections = new AtomicInteger();
    List<Socket> accepted = new CopyOnWriteArrayList<>();
    ExecutorService pool = Executors.newFixedThreadPool(9);
    try (ServerSocket silent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
      pool.submit(
          () -> {
            while (!silent.isClosed()) {
              accepted.add(silent.accept());
              connections.incrementAndGet();
            }
            return null;
          });
      RedisSharedBuckets store = store("redis://127.0.0.1:" + silent.getLocalPort());
      Callable<OptionalLong> request =
          () -> store.tryConsume(RateLimitSurface.REST, CallerId.of("a", "b"), 100, 20);

      for (Future<OptionalLong> answer : pool.invokeAll(Collections.nCopies(8, request))) {
        assertEquals(OptionalLong.empty(), answer.get());
      }

      assertEquals(1, connections.get());
      assertEquals(1.0, meters.counter(RedisSharedBuckets.ERROR_COUNTER).count());
      store.close();
    } finally {
      pool.shutdownNow();
      for (Socket socket : accepted) {
        socket.close();
      }
    }
  }
}
