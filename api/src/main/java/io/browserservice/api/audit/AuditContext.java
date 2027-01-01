package io.browserservice.api.audit;

import org.slf4j.MDC;

/** Hands the URL seen under a session lock to {@link AuditInterceptor}. */
public final class AuditContext {

  static final String PAGE_URL = "audit.pageUrl";

  private AuditContext() {}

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

  /** Forgets anything left from the request. */
  public static void clear() {
    MDC.remove(PAGE_URL);
  }
}
