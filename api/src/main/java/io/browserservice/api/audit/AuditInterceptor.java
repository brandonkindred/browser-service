package io.browserservice.api.audit;

import io.browserservice.api.dto.CaptureRequest;
import io.browserservice.api.dto.NavigateRequest;
import io.browserservice.api.dto.NavigateResponse;
import io.browserservice.api.dto.NavigateStatus;
import io.browserservice.api.error.SessionForbiddenException;
import io.browserservice.api.security.SsrfBlockedException;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionRegistry;
import jakarta.annotation.Priority;
import jakarta.enterprise.inject.Instance;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.Interceptor;
import jakarta.interceptor.InvocationContext;
import java.util.UUID;

/**
 * Records {@link Audited} operations. Its priority puts it outside the fault-tolerance interceptor,
 * so a retried call is recorded once, with its final outcome.
 */
@Audited
@Interceptor
@Priority(Interceptor.Priority.APPLICATION)
public class AuditInterceptor {

  private final SessionAudit audit;
  private final Instance<SessionRegistry> registry;

  /** Creates the interceptor. */
  public AuditInterceptor(SessionAudit audit, Instance<SessionRegistry> registry) {
    this.audit = audit;
    this.registry = registry;
  }

  // Every failure is recorded and rethrown unchanged.
  @SuppressWarnings("PMD.AvoidCatchingGenericException")
  @AroundInvoke
  Object around(InvocationContext context) throws Exception {
    Audited audited = context.getMethod().getAnnotation(Audited.class);
    Target target = Target.of(context.getParameters());
    // Only the owner's events may read or change the URL the session remembers.
    SessionHandle handle = lookUpOwned(target);
    AuditContext.takeUrl();

    Object result;
    try {
      result = context.proceed();
    } catch (SsrfBlockedException e) {
      write(audited, target, handle, AuditOutcome.BLOCKED, e.reason().name());
      throw e;
    } catch (SessionForbiddenException e) {
      write(audited, target, handle, AuditOutcome.DENIED, e.getClass().getSimpleName());
      throw e;
    } catch (Exception e) {
      // The class name only: messages can carry URLs or page content.
      write(audited, target, handle, AuditOutcome.FAILURE, e.getClass().getSimpleName());
      throw e;
    }
    if (!audited.failuresOnly()) {
      if (result instanceof NavigateResponse navigation
          && navigation.status() != NavigateStatus.LOADED) {
        write(audited, target, handle, AuditOutcome.FAILURE, navigation.status().name());
      } else {
        write(audited, target, handle, AuditOutcome.SUCCESS, null);
      }
    }
    return result;
  }

  // The URL asked for, else the one seen under the session lock, else (never locked) the current
  // one.
  private static String urlFor(Target target, SessionHandle handle) {
    String observed = AuditContext.takeUrl();
    if (target.url != null || handle == null) {
      return target.url;
    }
    if (observed == null) {
      return handle.record().auditUrl();
    }
    return observed.isEmpty() ? null : observed;
  }

  private SessionHandle lookUpOwned(Target target) {
    if (target.sessionId == null) {
      return null;
    }
    return registry
        .get()
        .find(target.sessionId)
        .filter(handle -> handle.record().owner().equals(target.caller))
        .orElse(null);
  }

  private void write(
      Audited audited, Target target, SessionHandle handle, AuditOutcome outcome, String reason) {
    String url = urlFor(target, handle);
    String sessionId = target.sessionId == null ? null : target.sessionId.toString();
    for (AuditType type : audited.value()) {
      audit.record(type, audited.action(), outcome, target.caller, sessionId, url, reason);
    }
  }

  private record Target(UUID sessionId, CallerId caller, String url) {
    static Target of(Object... parameters) {
      UUID sessionId = null;
      CallerId caller = null;
      String url = null;
      for (Object parameter : parameters) {
        if (parameter instanceof UUID id) {
          sessionId = id;
        } else if (parameter instanceof CallerId id) {
          caller = id;
        } else if (parameter instanceof NavigateRequest request) {
          url = request.url();
        } else if (parameter instanceof CaptureRequest request) {
          url = request.url();
        }
      }
      return new Target(sessionId, caller, url);
    }
  }
}
