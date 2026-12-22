package io.browserservice.api.config;

import io.quarkus.redis.datasource.ReactiveRedisDataSource;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Instance;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/**
 * Pings Redis at startup so a bad address or AUTH string shows up in the logs on deploy. Skipped
 * when {@code REDIS_HOSTS} is unset. A failure does not stop the API: rate limiting falls back to
 * per-pod limits.
 */
@ApplicationScoped
public class RedisStartupCheck {

  private static final Logger LOG = Logger.getLogger(RedisStartupCheck.class);

  private final Optional<String> hosts;
  private final Instance<ReactiveRedisDataSource> redis;

  RedisStartupCheck(
      @ConfigProperty(name = "REDIS_HOSTS") Optional<String> hosts,
      Instance<ReactiveRedisDataSource> redis) {
    this.hosts = hosts;
    this.redis = redis;
  }

  void onStart(@Observes StartupEvent event) {
    if (hosts.isEmpty()) {
      return;
    }
    redis
        .get()
        .execute("PING")
        .subscribe()
        .with(
            reply -> LOG.info("Connected to Redis"),
            failure -> LOG.error("Could not connect to Redis", failure));
  }
}
