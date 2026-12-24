package io.browserservice.api.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.ThreadPoolExecutor;
import org.junit.jupiter.api.Test;

class WebSocketBeansTest {

  @Test
  void watcherPoolIsFixedAtTheConfiguredSize() {
    ThreadPoolExecutor pool = WebSocketBeans.newWatcherPool(3);
    try {
      assertThat(pool.getCorePoolSize()).isEqualTo(3);
      assertThat(pool.getMaximumPoolSize()).isEqualTo(3);
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void nonPositiveWatcherPoolSizeNamesTheSetting() {
    assertThatThrownBy(() -> WebSocketBeans.newWatcherPool(0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("browserservice.web-socket.watcher-pool-size");
  }
}
