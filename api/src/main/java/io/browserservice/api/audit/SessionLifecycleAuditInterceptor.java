package io.browserservice.api.audit;

import io.browserservice.api.session.SessionRecord;
import jakarta.annotation.Priority;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.Interceptor;
import jakarta.interceptor.InvocationContext;

/**
 * Records CREATE where every {@code /v1} session starts: {@code SessionLifecycle}. That covers
 * capture's short-lived sessions too. {@link SessionEndedAuditListener} records the CLOSE, and the
 * WebDriver proxy writes its own CREATE.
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
      audit.record(
          AuditType.CREATE,
          "session.create",
          AuditOutcome.SUCCESS,
          opened.owner(),
          opened.id().toString(),
          opened.auditUrl(),
          null);
    }
    return result;
  }
}
