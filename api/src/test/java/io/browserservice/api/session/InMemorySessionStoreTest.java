package io.browserservice.api.session;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class InMemorySessionStoreTest extends SessionStoreContractTest {

  @Override
  protected Function<String, SessionStore> newBackend() {
    ConcurrentHashMap<UUID, InMemorySessionStore.Entry> sessions = new ConcurrentHashMap<>();
    return pod -> new InMemorySessionStore(pod, sessions);
  }

  @Test
  void eachProcessGetsItsOwnPodId() {
    assertThat(new InMemorySessionStore().podId()).isNotEqualTo(new InMemorySessionStore().podId());
  }
}
