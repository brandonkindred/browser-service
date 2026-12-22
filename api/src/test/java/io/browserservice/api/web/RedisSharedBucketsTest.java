package io.browserservice.api.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.browserservice.api.session.CallerId;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

class RedisSharedBucketsTest {

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

  private RedisSharedBuckets store(String url) {
    return new RedisSharedBuckets(Optional.ofNullable(url), Optional.empty(), meters);
  }

  @Test
  void answersUnavailableWhenRedisIsNotConfigured() {
    assertEquals(OptionalLong.empty(), store(null).tryConsume(CallerId.of("a", "b"), 100, 20));
  }

  @Test
  void answersUnavailableAndCountsOneErrorWhenRedisIsDown() {
    RedisSharedBuckets down = store("redis://127.0.0.1:1");
    for (int i = 0; i < 3; i++) {
      assertEquals(OptionalLong.empty(), down.tryConsume(CallerId.of("a", "b"), 100, 20));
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

    assertEquals(OptionalLong.of(0), first.tryConsume(caller, 1, 2));
    assertEquals(OptionalLong.of(0), second.tryConsume(caller, 1, 2));
    assertTrue(first.tryConsume(caller, 1, 2).orElseThrow() > 0);
    assertTrue(second.tryConsume(caller, 1, 2).orElseThrow() > 0);

    first.close();
    second.close();
  }
}
