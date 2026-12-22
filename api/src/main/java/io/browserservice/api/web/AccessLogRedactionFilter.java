package io.browserservice.api.web;

import io.quarkus.logging.LoggingFilter;
import java.util.logging.Filter;
import java.util.logging.LogRecord;
import java.util.regex.Pattern;
import org.jboss.logmanager.ExtLogRecord;

/**
 * Masks credentials in HTTP access log lines before they reach the console. It never drops a
 * record.
 *
 * <p>The header values named in {@code quarkus.http.access-log.pattern} are replaced with {@code
 * ***} ({@code -} when absent). Everything from the first header label to the end of the line is
 * rebuilt, so a header value cannot smuggle text past the mask by imitating a label. Tokens found
 * elsewhere in the line, such as a JWT in the query string, are masked too. Other log records, such
 * as Quarkus's request-failure error that repeats the URI, have JWTs and query secrets masked.
 */
@LoggingFilter(name = "access-log-redaction")
public final class AccessLogRedactionFilter implements Filter {

  static final String ACCESS_LOG_CATEGORY = "io.quarkus.http.access-log";

  private static final String[] HEADERS = {"Authorization", "Cookie", "Set-Cookie", "X-Caller-Id"};
  private static final Pattern JWT =
      Pattern.compile("eyJ[A-Za-z0-9_-]++\\.[A-Za-z0-9_-]++\\.[A-Za-z0-9_-]*+");
  private static final Pattern AUTH_SCHEME =
      Pattern.compile(
          "\\b(Bearer|Basic)(\\s++|%20)[A-Za-z0-9._~+/%=-]++", Pattern.CASE_INSENSITIVE);
  private static final Pattern QUERY_SECRET =
      Pattern.compile(
          "([?&](?:access_token|id_token|refresh_token|token|api_key|apikey|key)=)[^&\\s\"]++",
          Pattern.CASE_INSENSITIVE);

  @Override
  public boolean isLoggable(LogRecord record) {
    ExtLogRecord extended = record instanceof ExtLogRecord ext ? ext : null;
    String message = extended != null ? extended.getFormattedMessage() : record.getMessage();
    if (message == null) {
      return true;
    }
    String redacted =
        ACCESS_LOG_CATEGORY.equals(record.getLoggerName())
            ? redact(message)
            : redactUrlSecrets(message);
    if (!redacted.equals(message)) {
      if (extended != null) {
        extended.setMessage(redacted, ExtLogRecord.FormatStyle.NO_FORMAT);
      } else {
        record.setMessage(redacted);
      }
    }
    return true;
  }

  static String redact(String line) {
    String result = redactUrlSecrets(redactHeaders(line));
    return AUTH_SCHEME.matcher(result).replaceAll("$1 ***");
  }

  private static String redactHeaders(String line) {
    int start = line.indexOf(" " + HEADERS[0] + ": ");
    if (start < 0) {
      return line;
    }
    StringBuilder result = new StringBuilder(line.substring(0, start));
    int from = start;
    for (int i = 0; i < HEADERS.length; i++) {
      String label = (i == 0 ? " " : " | ") + HEADERS[i] + ": ";
      int at = line.indexOf(label, from);
      if (at < 0) {
        continue;
      }
      from = at + label.length();
      int end = i + 1 < HEADERS.length ? line.indexOf(" | " + HEADERS[i + 1] + ": ", from) : -1;
      String value = line.substring(from, end < 0 ? line.length() : end).trim();
      result.append(label).append("-".equals(value) ? "-" : "***");
    }
    return result.toString();
  }

  private static String redactUrlSecrets(String line) {
    String result = JWT.matcher(line).replaceAll("***");
    return QUERY_SECRET.matcher(result).replaceAll("$1***");
  }
}
