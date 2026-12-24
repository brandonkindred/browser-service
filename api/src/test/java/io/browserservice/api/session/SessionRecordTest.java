package io.browserservice.api.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.session.SessionRecord.ExpiryReason;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SessionRecordTest {

  private static final CallerId ALICE = CallerId.of("test-tenant", "alice");
  private static final Instant CREATED = Instant.parse("2026-01-01T00:00:00Z");

  private static SessionRecord record(String auditUrl) {
    return record(Duration.ofSeconds(10), Duration.ofSeconds(60), auditUrl);
  }

  private static SessionRecord record(Duration idleTtl, Duration absoluteTtl, String auditUrl) {
    return new SessionRecord(
        UUID.randomUUID(),
        ALICE,
        BrowserType.CHROME,
        false,
        CREATED,
        CREATED.plusSeconds(5),
        idleTtl,
        absoluteTtl,
        auditUrl);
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

  @Test
  void survivesSerializationRoundTrip() throws Exception {
    for (SessionRecord original :
        new SessionRecord[] {record(null), record("https://example.com/")}) {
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
  void openStartsBothClocksTogether() {
    SessionRecord session =
        SessionRecord.open(
            ALICE, BrowserType.ANDROID, Duration.ofSeconds(10), Duration.ofSeconds(60));

    assertThat(session.id()).isNotNull();
    assertThat(session.mobile()).isTrue();
    assertThat(session.lastUsedAt()).isEqualTo(session.createdAt());
    assertThat(session.auditUrl()).isNull();
  }

  @Test
  void rejectsNullOwner() {
    assertThatThrownBy(
            () ->
                SessionRecord.open(
                    null, BrowserType.CHROME, Duration.ofSeconds(10), Duration.ofSeconds(60)))
        .isInstanceOf(NullPointerException.class);
  }

  @Test
  void printsWithoutTheAuditUrl() {
    assertThat(record("https://example.com/?token=secret").toString())
        .contains("test-tenant:alice")
        .doesNotContain("secret", "example.com");
  }

  @Test
  void computesExpiryFromItsOwnFields() {
    SessionRecord record = record(null);
    Instant idleDeadline = CREATED.plusSeconds(15);

    assertThat(record.expiresAt()).isEqualTo(idleDeadline);
    assertThat(record.isExpired(idleDeadline)).isFalse();
    assertThat(record.isExpired(idleDeadline.plusMillis(1))).isTrue();
    assertThat(record.expiryReason(idleDeadline)).isEqualTo(ExpiryReason.IDLE);
  }

  @Test
  void expiresAtPrefersTheEarlierDeadline() {
    assertThat(record(Duration.ofSeconds(60), Duration.ofSeconds(10), null).expiresAt())
        .isEqualTo(CREATED.plusSeconds(10));
  }

  @Test
  void expiryReasonNamesTheDeadlineThatCrossed() {
    SessionRecord idle = record(Duration.ofSeconds(10), Duration.ofSeconds(60), null);
    SessionRecord absolute = record(Duration.ofSeconds(60), Duration.ofSeconds(10), null);

    assertThat(idle.expiryReason(CREATED.plusSeconds(20))).isEqualTo(ExpiryReason.IDLE);
    assertThat(absolute.expiryReason(CREATED.plusSeconds(10))).isEqualTo(ExpiryReason.ABSOLUTE);
  }

  @Test
  void expiryReasonBeforeAnyDeadlineNamesTheEarlierOne() {
    assertThat(record(null).expiryReason(CREATED)).isEqualTo(ExpiryReason.IDLE);
  }

  @Test
  void expiryReasonWhenBothCrossedPicksTheEarlierDeadline() {
    SessionRecord record = record(Duration.ofSeconds(30), Duration.ofSeconds(5), null);

    assertThat(record.expiryReason(CREATED.plusSeconds(600))).isEqualTo(ExpiryReason.ABSOLUTE);
  }

  @Test
  void expiryReasonWireValueIsLowercase() {
    assertThat(ExpiryReason.IDLE.wireValue()).isEqualTo("idle");
    assertThat(ExpiryReason.ABSOLUTE.wireValue()).isEqualTo("absolute");
  }
}
