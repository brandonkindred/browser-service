package io.browserservice.api.audit;

import jakarta.enterprise.util.Nonbinding;
import jakarta.interceptor.InterceptorBinding;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Writes audit events for a session operation. The method's {@code UUID}, {@code CallerId} and
 * request arguments supply the session, caller and target URL.
 */
@InterceptorBinding
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface Audited {

  /** Events to write, one record each. */
  @Nonbinding
  AuditType[] value() default {};

  /** Operation name, e.g. {@code element.action}. */
  @Nonbinding
  String action() default "";

  /** Record only failures: success is recorded elsewhere. */
  @Nonbinding
  boolean failuresOnly() default false;
}
