package io.browserservice.api.audit;

import io.browserservice.api.session.ManagedSession;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionRegistry;
import jakarta.annotation.Priority;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.Interceptor;
import jakarta.interceptor.InvocationContext;
import java.time.Instant;

/**
 * Records CREATE and CLOSE where every {@code /v1} session starts and ends: {@link
 * SessionRegistry}. That covers client closes, capture's short-lived sessions and the reaper alike.
 * Other kinds of session pass through unrecorded: the WebDriver proxy writes its own events.
 */
@AuditedRegistry
@Interceptor
@Priority(Interceptor.Priority.APPLICATION)
public class RegistryAuditInterceptor {

  private final SessionAudit audit;

  /** Creates the interceptor. */
  public RegistryAuditInterceptor(SessionAudit audit) {
    this.audit = audit;
  }

  @AroundInvoke
  Object around(InvocationContext context) throws Exception {
    Object argument = context.getParameters()[0];
    if (argument instanceof ManagedSession session) {
      Object result = context.proceed();
      if (session instanceof SessionHandle handle) {
        write(AuditType.CREATE, "session.create", handle);
      }
      return result;
    }
    SessionRegistry registry = (SessionRegistry) context.getTarget();
    SessionHandle handle = registry.find((String) argument, SessionHandle.class).orElse(null);
    Object result = context.proceed();
    if (handle != null && Boolean.TRUE.equals(result)) {
      String action = handle.isExpired(Instant.now()) ? "session.expire" : "session.close";
      write(AuditType.CLOSE, action, handle);
    }
    return result;
  }

  private void write(AuditType type, String action, SessionHandle handle) {
    audit.record(
        type,
        action,
        AuditOutcome.SUCCESS,
        handle.owner(),
        handle.id().toString(),
        handle.auditUrl(),
        null);
  }
}
