package io.browserservice.api.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.browserservice.api.error.CaptureExpiredException;
import io.browserservice.api.error.CaptureNotFoundException;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What every {@link CaptureStore} must do. Extend it once per implementation. */
abstract class CaptureStoreContractTest {

  static final CallerId ALICE = CallerId.of("acme", "alice");

  private static final CallerId[] OTHERS = {
    CallerId.of("acme", "bob"), CallerId.of("other", "alice")
  };

  /** An empty store with room for at least a few small captures. */
  abstract CaptureStore store();

  @Test
  void ownerFetchesWhatWasPut() {
    CaptureStore store = store();
    UUID first = store.put(ALICE, new byte[] {1, 2, 3}, 100, 50);
    UUID second = store.put(ALICE, new byte[] {4}, 1, 1);

    CaptureStore.CaptureEntry entry = store.get(first, ALICE);

    assertThat(entry.pngBytes()).containsExactly(1, 2, 3);
    assertThat(entry.width()).isEqualTo(100);
    assertThat(entry.height()).isEqualTo(50);
    assertThat(entry.owner()).isEqualTo(ALICE);
    assertThat(store.get(second, ALICE).pngBytes()).containsExactly(4);
  }

  @Test
  void unknownIdIsNotFound() {
    CaptureStore store = store();
    assertThatThrownBy(() -> store.get(UUID.randomUUID(), ALICE))
        .isInstanceOf(CaptureNotFoundException.class);
  }

  @Test
  void expiredCaptureIsRefused() {
    CaptureStore store = store();
    UUID id = store.put(ALICE, new byte[] {1}, 1, 1, Duration.ofSeconds(-1));

    assertThatThrownBy(() -> store.get(id, ALICE)).isInstanceOf(CaptureExpiredException.class);
  }

  @Test
  void anotherCallersCaptureIsNotFoundEvenOnceExpired() {
    CaptureStore store = store();
    UUID live = store.put(ALICE, new byte[] {1}, 1, 1);
    UUID expired = store.put(ALICE, new byte[] {2}, 1, 1, Duration.ofSeconds(-1));

    for (CallerId other : OTHERS) {
      assertThatThrownBy(() -> store.get(live, other)).isInstanceOf(CaptureNotFoundException.class);
      assertThatThrownBy(() -> store.get(expired, other))
          .isInstanceOf(CaptureNotFoundException.class);
    }
    assertThat(store.get(live, ALICE).pngBytes()).containsExactly(1);
  }
}
