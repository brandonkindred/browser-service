package io.browserservice.api.audit;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.interceptor.InvocationContext;

/** Lets a test in another package run a failure through the {@code /v1} audit interceptor. */
public final class V1AuditProbe {

  private V1AuditProbe() {}

  /** Makes an audited operation throw {@code error}, writing its event to {@code audit}. */
  public static void fail(SessionAudit audit, Exception error) {
    try {
      InvocationContext operation = mock(InvocationContext.class);
      when(operation.getMethod()).thenReturn(V1AuditProbe.class.getDeclaredMethod("operation"));
      when(operation.getParameters()).thenReturn(new Object[0]);
      when(operation.proceed()).thenThrow(error);
      assertThatThrownBy(() -> new AuditInterceptor(audit, null).around(operation)).isSameAs(error);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  @Audited(value = AuditType.DOM_ACTION, action = "probe")
  static void operation() {}
}
