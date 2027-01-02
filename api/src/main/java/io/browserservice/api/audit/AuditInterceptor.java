package io.browserservice.api.audit;

import io.browserservice.api.context.CallContext;
import io.browserservice.api.dto.CaptureRequest;
import io.browserservice.api.dto.NavigateRequest;
import io.browserservice.api.dto.NavigateResponse;
import io.browserservice.api.dto.NavigateStatus;
import io.browserservice.api.error.SessionForbiddenException;
import io.browserservice.api.security.SsrfBlockedException;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.SessionKind;
import io.browserservice.api.session.SessionRecord;
import io.browserservice.api.session.SessionStore;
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
  private final Instance<SessionStore> store;

  /** Creates the interceptor. */
  public AuditInterceptor(SessionAudit audit, Instance<SessionStore> store) {
    this.audit = audit;
    this.store = store;
  }

  // Every failure is recorded and rethrown unchanged.
  @SuppressWarnings("PMD.AvoidCatchingGenericException")
  @AroundInvoke
  Object around(InvocationContext context) throws Exception {
    Audited audited = context.getMethod().getAnnotation(Audited.class);
    Target target = Target.of(context.getParameters());
    // Only the owner's events may read or change the URL the session remembers.
    SessionRecord session = lookUpOwned(target);
    CallContext.takePageUrl();

    Object result;
    try {
      result = context.proceed();
    } catch (SsrfBlockedException e) {
      write(audited, target, session, AuditOutcome.BLOCKED, e.reason().name());
      throw e;
    } catch (SessionForbiddenException e) {
      write(audited, target, session, AuditOutcome.DENIED, e.getClass().getSimpleName());
      throw e;
    } catch (Exception e) {
      // The class name only: messages can carry URLs or page content.
      write(audited, target, session, AuditOutcome.FAILURE, e.getClass().getSimpleName());
      throw e;
    }
    if (!audited.failuresOnly()) {
      if (result instanceof NavigateResponse navigation
          && navigation.status() != NavigateStatus.LOADED) {
        write(audited, target, session, AuditOutcome.FAILURE, navigation.status().name());
      } else {
        write(audited, target, session, AuditOutcome.SUCCESS, null);
      }
    }
    return result;
  }

  // The URL asked for, else the one seen under the session lock, else (never locked) the current
  // one.
  private String urlFor(Target target, SessionRecord session) {
    String observed = CallContext.takePageUrl();
    if (target.url != null || session == null) {
      return target.url;
    }
    if (observed == null) {
      // As it is now, unless the session has closed since the operation began.
      return store.get().lookup(session.id()).found().orElse(session).auditUrl();
    }
    return observed.isEmpty() ? null : observed;
  }

  private SessionRecord lookUpOwned(Target target) {
    if (target.sessionId == null) {
      return null;
    }
    return store
        .get()
        .lookup(target.sessionId)
        .found()
        .filter(session -> session.kind() == SessionKind.V1)
        .filter(session -> session.owner().equals(target.caller))
        .orElse(null);
  }

  private void write(
      Audited audited, Target target, SessionRecord session, AuditOutcome outcome, String reason) {
    String url = urlFor(target, session);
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
