package io.browserservice.api.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.logging.Level;
import java.util.logging.LogRecord;
import org.junit.jupiter.api.Test;

class AccessLogRedactionFilterTest {

  private static final String PREFIX = "127.0.0.1 - alice [t] \"GET /v1/sessions HTTP/1.1\" 200 2";

  @Test
  void masksPresentHeadersAndKeepsAbsentOnesAsDash() {
    String line = line("Bearer DEADBEEF", "sid=abc123", "-", "-");
    assertEquals(line("***", "***", "-", "-"), AccessLogRedactionFilter.redact(line));
  }

  @Test
  void valueThatImitatesLabelDoesNotLeak() {
    String redacted =
        AccessLogRedactionFilter.redact(line("-", "a=1 | Set-Cookie: s3cret", "-", "bob"));
    assertFalse(redacted.contains("s3cret"), redacted);
    assertFalse(redacted.contains("bob"), redacted);
  }

  @Test
  void masksTokensOutsideTheHeaderFields() {
    assertEquals(
        "\"GET /cb?access_token=***&x=1\" *** Bearer ***",
        AccessLogRedactionFilter.redact(
            "\"GET /cb?access_token=abc.def&x=1\" eyJhbGci.eyJzdWIi.c2ln Bearer DEADBEEF"));
  }

  private static String line(String authorization, String cookie, String setCookie, String caller) {
    return String.format(
        "%s Authorization: %s | Cookie: %s | Set-Cookie: %s | X-Caller-Id: %s",
        PREFIX, authorization, cookie, setCookie, caller);
  }

  @Test
  void masksQuerySecretsInOtherLoggersOnly() {
    LogRecord record =
        new LogRecord(Level.SEVERE, "Request to /v1?token=s3cret failed: Basic authentication");
    record.setLoggerName("io.quarkus.vertx.http.runtime.QuarkusErrorHandler");
    assertTrue(new AccessLogRedactionFilter().isLoggable(record));
    assertEquals("Request to /v1?token=*** failed: Basic authentication", record.getMessage());
  }
}
