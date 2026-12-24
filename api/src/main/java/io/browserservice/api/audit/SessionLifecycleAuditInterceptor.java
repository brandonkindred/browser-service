package io.browserservice.api.audit;

import io.browserservice.api.session.SessionRecord;
import jakarta.annotation.Priority;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.Interceptor;
import jakarta.interceptor.InvocationContext;
import java.time.Instant;
import java.util.Optional;

/**
 * Records CREATE and CLOSE where every {@code /v1} session starts and ends: {@code
 * SessionLifecycle}. That covers client closes, capture's short-lived sessions and the reaper
 * alike. The WebDriver proxy writes its own events.
 */
@AuditedSessions
@Interceptor
@Priority(Interceptor.Priority.APPLICATION)
public class SessionLifecycleAuditInterceptor {

  private final SessionAudit audit;

  /** Creates the interceptor. */
  public SessionLifecycleAuditInterceptor(SessionAudit audit) {
    this.audit = audit;
  }

  @AroundInvoke
  Object around(InvocationContext context) throws Exception {
    Object result = context.proceed();
    if (context.getParameters()[0] instanceof SessionRecord opened) {
      write(AuditType.CREATE, "session.create", opened);
    } else if (result instanceof Optional<?> closed
        && closed.orElse(null) instanceof SessionRecord session) {
      String action = session.isExpired(Instant.now()) ? "session.expire" : "session.close";
      write(AuditType.CLOSE, action, session);
    }
    return result;
  }

  private void write(AuditType type, String action, SessionRecord session) {
    audit.record(
        type,
        action,
        AuditOutcome.SUCCESS,
        session.owner(),
        session.id().toString(),
        session.auditUrl(),
        null);
  }
}
