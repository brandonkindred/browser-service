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
import java.nio.charset.StandardCharsets;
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
        new SessionTarget.Engine(BrowserType.CHROME),
        CREATED,
        CREATED.plusSeconds(5),
        idleTtl,
        absoluteTtl,
        auditUrl);
  }

  private static SessionRecord gridRecord(String browserName) {
    return SessionRecord.openOnGrid(
        ALICE,
        new SessionTarget.Grid("grid-session-1", browserName),
        Duration.ofSeconds(10),
        Duration.ofSeconds(60));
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
        new SessionRecord[] {record(null), record("https://example.com/"), gridRecord("msedge")}) {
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
  void openedRecordIsVersionOne() {
    SessionRecord session = record(null);

    assertThat(session.kind()).isEqualTo(SessionKind.V1);
    assertThat(session.browserType()).isEqualTo(BrowserType.CHROME);
  }

  @Test
  void describesGridSessions() {
    SessionRecord session = gridRecord("MicrosoftEdge");

    assertThat(session.kind()).isEqualTo(SessionKind.WD_HUB);
    assertThat(session.target())
        .isEqualTo(new SessionTarget.Grid("grid-session-1", "MicrosoftEdge"));
    assertThat(session.mobile()).isFalse();
    assertThatThrownBy(session::browserType).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void gridRecordKeepsTheRowIdDerivedFromTheGridSessionId() {
    assertThat(gridRecord("chrome").id())
        .isEqualTo(UUID.nameUUIDFromBytes("grid-session-1".getBytes(StandardCharsets.UTF_8)));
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
    assertThat(record.expiryReason(false)).isEqualTo(ExpiryReason.IDLE);
  }

  @Test
  void runningCommandLeavesOnlyTheAbsoluteLimit() {
    assertThat(record(null).expiryReason(true)).isEqualTo(ExpiryReason.ABSOLUTE);
  }

  @Test
  void expiryReasonWireValueIsLowercase() {
    assertThat(ExpiryReason.IDLE.wireValue()).isEqualTo("idle");
    assertThat(ExpiryReason.ABSOLUTE.wireValue()).isEqualTo("absolute");
  }
}
