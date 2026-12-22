package io.browserservice.api.audit;

import org.slf4j.MDC;

/**
 * Request facts the services can't see: token id and client address. Set by the REST filter and the
 * WebSocket dispatcher for the duration of one request.
 */
public final class AuditContext {

  static final String JTI = "audit.jti";
  static final String CLIENT_IP = "audit.clientIp";
  static final String FORWARDED_FOR = "audit.forwardedFor";
  static final String PAGE_URL = "audit.pageUrl";

  private AuditContext() {}

  /** Binds the values to the current request. Null values are left unset. */
  public static void set(String jti, String clientIp, String forwardedFor) {
    put(JTI, jti);
    put(CLIENT_IP, clientIp);
    put(FORWARDED_FOR, forwardedFor);
  }

  /**
   * Notes the session's URL while its lock is held, so the event names the page the operation ran
   * against even if another request navigates right afterwards. An empty string means no URL yet.
   */
  public static void observeUrl(String url) {
    MDC.put(PAGE_URL, url == null ? "" : url);
  }

  /** Returns and forgets the last observed URL; null if no session lock was taken. */
  static String takeUrl() {
    String url = MDC.get(PAGE_URL);
    MDC.remove(PAGE_URL);
    return url;
  }

  /** Removes everything added for the request. */
  public static void clear() {
    MDC.remove(JTI);
    MDC.remove(CLIENT_IP);
    MDC.remove(FORWARDED_FOR);
    MDC.remove(PAGE_URL);
  }

  private static void put(String key, String value) {
    if (value == null) {
      MDC.remove(key);
    } else {
      MDC.put(key, value);
    }
  }
}
