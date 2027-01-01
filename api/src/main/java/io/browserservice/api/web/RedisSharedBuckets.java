package io.browserservice.api.web;

import io.browserservice.api.session.CallerId;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.distributed.ExpirationAfterWriteStrategy;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.github.bucket4j.redis.lettuce.Bucket4jLettuce;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.codec.ByteArrayCodec;
import io.lettuce.core.codec.RedisCodec;
import io.lettuce.core.codec.StringCodec;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/**
 * Bucket4j buckets in Redis, stored under {@code bucket:<rpm>-<burst>:<tenant>:<subject>}
 * (WebSocket buckets under {@code bucket:ws:...}) and expired once they would be full again. Does
 * nothing when {@code REDIS_HOSTS} is unset.
 *
 * <p>The limits are part of the key because Redis keeps a bucket's original configuration; a
 * changed setting therefore starts fresh buckets instead of being ignored for active callers.
 *
 * <p>A Redis failure must not stall or fail requests: calls time out quickly, the answer is then
 * "unavailable" (so the caller limits locally), and Redis is left alone for a short while.
 */
@ApplicationScoped
public class RedisSharedBuckets implements SharedBuckets {

  static final String KEY_PREFIX = "bucket:";
  static final String ERROR_COUNTER = "bs_rate_limit_backend_errors";

  private static final Logger LOG = Logger.getLogger(RedisSharedBuckets.class);
  private static final Duration TIMEOUT = Duration.ofMillis(250);
  private static final long RETRY_AFTER_FAILURE_NANOS = TimeUnit.SECONDS.toNanos(5);

  private final Optional<RedisURI> uri;
  private final Counter errors;
  private final Lock connecting = new ReentrantLock();
  private RedisClient client;
  private volatile ProxyManager<String> buckets;
  private volatile long retryAtNanos = System.nanoTime();

  /** Constructs the store from the {@code REDIS_HOSTS} and {@code REDIS_PASSWORD} settings. */
  @Inject
  public RedisSharedBuckets(
      @ConfigProperty(name = "REDIS_HOSTS") Optional<String> hosts,
      @ConfigProperty(name = "REDIS_PASSWORD") Optional<String> password,
      MeterRegistry meters) {
    this.uri = hosts.map(host -> redisUri(host, password));
    this.errors = meters.counter(ERROR_COUNTER);
  }

  private static RedisURI redisUri(String host, Optional<String> password) {
    RedisURI result = RedisURI.create(host);
    password.ifPresent(secret -> result.setPassword((CharSequence) secret));
    result.setTimeout(TIMEOUT);
    return result;
  }

  // Whatever the store throws, the request must still be served.
  @SuppressWarnings("PMD.AvoidCatchingGenericException")
  @Override
  public OptionalLong tryConsume(
      RateLimitSurface surface, CallerId caller, long requestsPerMinute, long burst) {
    if (uri.isEmpty() || backingOff()) {
      return OptionalLong.empty();
    }
    try {
      ProxyManager<String> store = connect();
      if (store == null) {
        return OptionalLong.empty();
      }
      BucketConfiguration configuration =
          BucketConfiguration.builder()
              .addLimit(
                  limit ->
                      limit.capacity(burst).refillGreedy(requestsPerMinute, Duration.ofMinutes(1)))
              .build();
      ConsumptionProbe probe =
          store
              .builder()
              .build(
                  KEY_PREFIX
                      + surface.redisPrefix()
                      + requestsPerMinute
                      + "-"
                      + burst
                      + ":"
                      + caller.value(),
                  () -> configuration)
              .tryConsumeAndReturnRemaining(1);
      return OptionalLong.of(probe.isConsumed() ? 0 : probe.getNanosToWaitForRefill());
    } catch (RuntimeException e) {
      retryAtNanos = System.nanoTime() + RETRY_AFTER_FAILURE_NANOS;
      errors.increment();
      LOG.warn("Rate limit store unavailable; limiting per pod for now", e);
      return OptionalLong.empty();
    }
  }

  private boolean backingOff() {
    return System.nanoTime() - retryAtNanos < 0;
  }

  /**
   * Returns the store, connecting on first use. Only one thread connects at a time; the rest get
   * {@code null} at once rather than queueing behind an attempt that may be about to time out.
   */
  // The connection lives as long as the client, whose shutdown closes it.
  @SuppressWarnings("PMD.CloseResource")
  private ProxyManager<String> connect() {
    ProxyManager<String> current = buckets;
    if (current != null || !connecting.tryLock()) {
      return current;
    }
    boolean failed = true;
    try {
      // The attempt this thread raced with may have just failed.
      if (buckets == null && !backingOff()) {
        if (client == null) {
          client = RedisClient.create(uri.orElseThrow());
          client.setOptions(
              ClientOptions.builder()
                  .socketOptions(SocketOptions.builder().connectTimeout(TIMEOUT).build())
                  .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                  .build());
        }
        StatefulRedisConnection<String, byte[]> connection =
            client.connect(RedisCodec.of(StringCodec.UTF8, ByteArrayCodec.INSTANCE));
        buckets =
            Bucket4jLettuce.casBasedBuilder(connection)
                .expirationAfterWrite(
                    ExpirationAfterWriteStrategy.basedOnTimeForRefillingBucketUpToMax(
                        Duration.ofSeconds(10)))
                .requestTimeout(TIMEOUT)
                .build();
      }
      failed = false;
      return buckets;
    } finally {
      // Set the back-off before releasing the lock, so no waiting thread retries straight away.
      if (failed) {
        retryAtNanos = System.nanoTime() + RETRY_AFTER_FAILURE_NANOS;
      }
      connecting.unlock();
    }
  }

  @PreDestroy
  void close() {
    if (client != null) {
      client.shutdown(Duration.ZERO, Duration.ofSeconds(1));
    }
  }
}
