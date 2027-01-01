package io.browserservice.api.session;

import io.browserservice.api.error.CallerUnidentifiedException;
import io.browserservice.api.error.ErrorCode;
import org.eclipse.microprofile.jwt.JsonWebToken;

/**
 * The one place that turns the claims of a verified token into a {@link CallerId}. REST and the
 * WebSocket both use it, so they accept exactly the same tokens. It does not verify the token.
 */
public final class CallerClaims {

  private CallerClaims() {}

  /**
   * Returns the caller that {@code token} names: {@code tenant_id} is the tenant half and {@code
   * sub} the subject half.
   *
   * @throws CallerUnidentifiedException with {@code missing_subject_claim}, {@code
   *     missing_tenant_claim} or {@code invalid_claims}
   */
  public static CallerId callerOf(JsonWebToken token) {
    String subject = token.getSubject();
    if (subject == null || subject.isBlank()) {
      throw new CallerUnidentifiedException(
          ErrorCode.MISSING_SUBJECT_CLAIM, "sub claim is missing");
    }
    // getClaim returns Object: a number, array or object here must be a 401, not a
    // ClassCastException.
    Object tenantClaim = token.getClaim("tenant_id");
    if (!(tenantClaim instanceof String tenantId) || tenantId.isBlank()) {
      throw new CallerUnidentifiedException(
          ErrorCode.MISSING_TENANT_CLAIM, "tenant_id claim is missing or not a string");
    }
    try {
      return CallerId.of(tenantId, subject);
    } catch (IllegalArgumentException e) {
      throw new CallerUnidentifiedException(ErrorCode.INVALID_CLAIMS, e.getMessage(), e);
    }
  }
}
