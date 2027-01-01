package io.browserservice.api.context;

import io.browserservice.api.session.CallerId;
import org.slf4j.MDC;

/**
 * The facts about the request or command that this thread is serving. Every surface opens it with
 * {@link #open} and ends it with {@link #close}. Code reads the facts from here; the copies in the
 * logging context are there for log lines only.
 *
 * <p>Values that are unknown or don't apply are null. {@code pageUrl} is the session's URL as last
 * seen under its lock: null if no lock was taken, empty if the session had no URL yet.
 */
public record CallContext(
    String requestId,
    CallerId caller,
    String tokenId,
    String clientIp,
    String forwardedFor,
    String pageUrl) {

  private static final String REQUEST_ID_KEY = "requestId";
  private static final String TOKEN_ID_KEY = "audit.jti";
  private static final String CLIENT_IP_KEY = "audit.clientIp";
  private static final String FORWARDED_FOR_KEY = "audit.forwardedFor";

  private static final ThreadLocal<CallContext> CURRENT = new ThreadLocal<>();

  /** A context that so far has only its request id. */
  public static CallContext of(String requestId) {
    return new CallContext(requestId, null, null, null, null, null);
  }

  /** This context with what is known once the caller has been authenticated. */
  public CallContext authenticated(
      CallerId caller, String tokenId, String clientIp, String forwardedFor) {
    return new CallContext(requestId, caller, tokenId, clientIp, forwardedFor, pageUrl);
  }

  /** Binds {@code context} to this thread, replacing anything an earlier request left. */
  public static void open(CallContext context) {
    CURRENT.set(context);
    log(REQUEST_ID_KEY, context.requestId);
    log(TOKEN_ID_KEY, context.tokenId);
    log(CLIENT_IP_KEY, context.clientIp);
    log(FORWARDED_FOR_KEY, context.forwardedFor);
  }

  /** Ends the request on this thread. */
  public static void close() {
    CURRENT.remove();
    MDC.remove(REQUEST_ID_KEY);
    MDC.remove(TOKEN_ID_KEY);
    MDC.remove(CLIENT_IP_KEY);
    MDC.remove(FORWARDED_FOR_KEY);
  }

  /** The context bound to this thread, or null outside a request. */
  public static CallContext current() {
    return CURRENT.get();
  }

  /**
   * Notes the session's URL while its lock is held, so the audit event names the page the operation
   * ran against even if another request navigates right afterwards. Does nothing outside a request.
   */
  public static void observePageUrl(String url) {
    setPageUrl(url == null ? "" : url);
  }

  /** Returns and forgets {@link #pageUrl()}; null outside a request. */
  public static String takePageUrl() {
    CallContext context = CURRENT.get();
    if (context == null) {
      return null;
    }
    setPageUrl(null);
    return context.pageUrl;
  }

  private static void setPageUrl(String url) {
    CallContext context = CURRENT.get();
    if (context != null) {
      CURRENT.set(
          new CallContext(
              context.requestId,
              context.caller,
              context.tokenId,
              context.clientIp,
              context.forwardedFor,
              url));
    }
  }

  /**
   * Runs {@code action} with {@code context}, which may be null, then puts this thread's own back.
   * The logging context is left alone.
   */
  public static void runAs(CallContext context, Runnable action) {
    CallContext own = CURRENT.get();
    bind(context);
    try {
      action.run();
    } finally {
      bind(own);
    }
  }

  private static void bind(CallContext context) {
    if (context == null) {
      CURRENT.remove();
    } else {
      CURRENT.set(context);
    }
  }

  private static void log(String key, String value) {
    if (value == null) {
      MDC.remove(key);
    } else {
      MDC.put(key, value);
    }
  }
}
