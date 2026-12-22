package io.browserservice.api.audit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SessionAuditTest {

  @Test
  void sanitizeDropsCredentialsAndKeepsTheRest() {
    assertThat(
            SessionAudit.sanitize("https://bob:pw@example.com/a?q=1&access_token=abc#id_token=x"))
        .isEqualTo("https://***@example.com/a?q=1&access_token=***#id_token=***");
    assertThat(SessionAudit.sanitize("https://example.com/r/eyJh.eyJi.sig"))
        .isEqualTo("https://example.com/r/***");
    assertThat(SessionAudit.sanitize("https://example.com/?email=a@b.example"))
        .isEqualTo("https://example.com/?email=a@b.example");
    assertThat(SessionAudit.sanitize(null)).isNull();
    assertThat(SessionAudit.sanitize("https://example.com/" + "a".repeat(5000)))
        .hasSize(SessionAudit.MAX_URL);
  }

  @Test
  void clientAddressIgnoresEntriesTheClientPrepended() {
    ClientAddress direct = new ClientAddress(1);
    ClientAddress behindLb = new ClientAddress(2);
    assertThat(direct.resolve("6.6.6.6, 203.0.113.9", "10.0.0.1")).isEqualTo("203.0.113.9");
    assertThat(behindLb.resolve("6.6.6.6, 203.0.113.9, 34.0.0.1", "10.0.0.1"))
        .isEqualTo("203.0.113.9");
    assertThat(behindLb.resolve("203.0.113.9", "10.0.0.1")).isEqualTo("10.0.0.1");
    assertThat(direct.resolve(null, "10.0.0.1")).isEqualTo("10.0.0.1");
  }
}
