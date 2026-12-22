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

  private AuditContext() {}

  /** Binds the values to the current request. Null values are left unset. */
  public static void set(String jti, String clientIp, String forwardedFor) {
    put(JTI, jti);
    put(CLIENT_IP, clientIp);
    put(FORWARDED_FOR, forwardedFor);
  }

  /** Removes everything {@link #set} added. */
  public static void clear() {
    MDC.remove(JTI);
    MDC.remove(CLIENT_IP);
    MDC.remove(FORWARDED_FOR);
  }

  private static void put(String key, String value) {
    if (value == null) {
      MDC.remove(key);
    } else {
      MDC.put(key, value);
    }
  }
}
