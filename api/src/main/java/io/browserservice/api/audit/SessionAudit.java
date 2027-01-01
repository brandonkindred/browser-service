package io.browserservice.api.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.browserservice.api.context.CallContext;
import io.browserservice.api.session.CallerId;
import jakarta.enterprise.context.ApplicationScoped;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Writes one JSON line per event to stdout through the {@code browserservice.audit} logger. Cloud
 * Logging parses it and a log sink carries it to BigQuery. See {@code docs/data-handling.md}; the
 * field names there and in {@code terraform/modules/audit} must match these.
 */
// Two loggers on purpose: one is the audit stream, the other reports failures to write it.
@SuppressWarnings("PMD.MoreThanOneLogger")
@ApplicationScoped
public class SessionAudit {

  static final String LOGGER = "browserservice.audit";
  static final String LOG_TYPE = "session_audit";
  static final int MAX_URL = 2048;

  private static final Logger AUDIT = LoggerFactory.getLogger(LOGGER);
  private static final Logger log = LoggerFactory.getLogger(SessionAudit.class);
  private static final Pattern USER_INFO = Pattern.compile("^([a-zA-Z][a-zA-Z0-9+.-]*://)[^/?#]*@");
  private static final Pattern SECRET =
      Pattern.compile(
          "([?&#](?:access_token|id_token|refresh_token|token|api_key|apikey|key|password)=)[^&#]+",
          Pattern.CASE_INSENSITIVE);
  private static final Pattern JWT =
      Pattern.compile("eyJ[A-Za-z0-9_-]++\\.[A-Za-z0-9_-]++\\.[A-Za-z0-9_-]*+");

  private final ObjectMapper mapper;

  /** Creates the writer. */
  public SessionAudit(ObjectMapper mapper) {
    this.mapper = mapper;
  }

  /** Writes an event. Never throws: auditing must not fail the request. */
  @SuppressWarnings("PMD.AvoidCatchingGenericException")
  public void record(
      AuditType type,
      String action,
      AuditOutcome outcome,
      CallerId caller,
      String sessionId,
      String targetUrl,
      String reason) {
    try {
      Map<String, Object> event = new LinkedHashMap<>();
      event.put("log_type", LOG_TYPE);
      event.put("event_time", Instant.now().toString());
      event.put("event_type", type.name());
      event.put("action", action);
      event.put("outcome", outcome.name());
      event.put("reason", reason);
      event.put("caller_id", caller == null ? null : caller.value());
      event.put("tenant_id", caller == null ? null : caller.tenantId());
      event.put("session_id", sessionId);
      CallContext request = CallContext.current();
      event.put("jti", request == null ? null : request.tokenId());
      event.put("client_ip", request == null ? null : request.clientIp());
      event.put("forwarded_for", request == null ? null : request.forwardedFor());
      event.put("target_url", sanitize(targetUrl));
      event.put("request_id", request == null ? null : request.requestId());
      AUDIT.info(mapper.writeValueAsString(event));
    } catch (JsonProcessingException | RuntimeException e) {
      log.error("failed to write {} audit event for session {}", type, sessionId, e);
    }
  }

  /** Drops credentials from a URL and bounds its length. The rest is kept, and is PII. */
  static String sanitize(String url) {
    if (url == null) {
      return null;
    }
    String result = USER_INFO.matcher(url).replaceFirst("$1***@");
    result = SECRET.matcher(result).replaceAll("$1***");
    result = JWT.matcher(result).replaceAll("***");
    return result.length() > MAX_URL ? result.substring(0, MAX_URL) : result;
  }
}
