package io.browserservice.api.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.looksee.browser.Browser;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.session.ManagedSession.ExpiryReason;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class SessionRecordTest {

  private static final Instant CREATED = Instant.parse("2026-01-01T00:00:00Z");

  private static SessionRecord record(String auditUrl, boolean closed) {
    return new SessionRecord(
        UUID.randomUUID(),
        CallerId.of("test-tenant", "alice"),
        BrowserType.CHROME,
        false,
        CREATED,
        CREATED.plusSeconds(5),
        Duration.ofSeconds(10),
        Duration.ofSeconds(60),
        auditUrl,
        closed);
  }

  private static Object roundTrip(Object value) throws IOException, ClassNotFoundException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
      out.writeObject(value);
    }
    try (ObjectInputStream in =
        new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
      return in.readObject();
    }
  }

  private static SessionHandle handle(Browser browser) {
    return SessionHandle.desktop(
        browser,
        CallerId.of("test-tenant", "alice"),
        BrowserType.CHROME,
        Duration.ofSeconds(30),
        Duration.ofSeconds(60));
  }

  @Test
  void survivesSerializationRoundTrip() throws Exception {
    for (SessionRecord original :
        new SessionRecord[] {record(null, false), record("https://example.com/", true)}) {
      assertThat(roundTrip(original)).isNotSameAs(original).isEqualTo(original);
    }
  }

  @Test
  void everyComponentIsPlainSerializableData() {
    assertThat(SessionRecord.class.getRecordComponents())
        .allSatisfy(
            component -> {
              Class<?> type = component.getType();
              assertThat(type.isPrimitive() || Serializable.class.isAssignableFrom(type))
                  .as(component.getName())
                  .isTrue();
            });
  }

  @Test
  void computesExpiryFromItsOwnFields() {
    SessionRecord record = record(null, false);
    Instant idleDeadline = CREATED.plusSeconds(15);

    assertThat(record.expiresAt()).isEqualTo(idleDeadline);
    assertThat(record.isExpired(idleDeadline)).isFalse();
    assertThat(record.isExpired(idleDeadline.plusMillis(1))).isTrue();
    assertThat(record.expiryReason(idleDeadline)).isEqualTo(ExpiryReason.IDLE);
  }

  @Test
  void handleChangesLeaveEarlierSnapshotsAlone() {
    SessionHandle handle = handle(mock(Browser.class));
    final SessionRecord before = handle.record();

    handle.auditUrl("https://example.com/");
    handle.touch();
    handle.closeOnce();

    assertThat(before.auditUrl()).isNull();
    assertThat(before.closed()).isFalse();
    assertThat(handle.record().id()).isEqualTo(before.id());
    assertThat(handle.record().auditUrl()).isEqualTo("https://example.com/");
    assertThat(handle.record().lastUsedAt()).isAfterOrEqualTo(before.lastUsedAt());
    assertThat(handle.record().closed()).isTrue();
  }

  @Test
  void concurrentCloseAndUpdatesCloseTheDriverOnceAndStayClosed() throws Exception {
    int threads = 8;
    try (var pool = Executors.newFixedThreadPool(threads)) {
      for (int round = 0; round < 50; round++) {
        Browser browser = mock(Browser.class);
        SessionHandle handle = handle(browser);
        CyclicBarrier start = new CyclicBarrier(threads);
        var results =
            pool.invokeAll(
                IntStream.range(0, threads)
                    .<Callable<Boolean>>mapToObj(
                        i ->
                            () -> {
                              start.await();
                              if (i % 2 == 0) {
                                return handle.closeOnce();
                              }
                              handle.touch();
                              handle.auditUrl("https://example.com/");
                              return false;
                            })
                    .toList());
        int winners = 0;
        for (var result : results) {
          winners += result.get() ? 1 : 0;
        }
        assertThat(winners).isEqualTo(1);
        assertThat(handle.isClosed()).isTrue();
        assertThat(handle.auditUrl()).isEqualTo("https://example.com/");
        verify(browser, times(1)).close();
      }
    }
  }
}
