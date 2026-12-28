package io.browserservice.api.security;

import io.browserservice.api.session.CallerId;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Decides whether a caller may navigate a browser to a URL. Every surface that takes an explicit
 * navigation asks here, so navigation rules change in one place.
 *
 * <p>Check session ownership first: a block reason reveals what a host name resolves to.
 */
@Singleton
public class NavigationPolicy {

  private final UrlSafetyValidator urlValidator;

  /** Creates the policy on top of the SSRF guard. */
  @Inject
  public NavigationPolicy(UrlSafetyValidator urlValidator) {
    this.urlValidator = urlValidator;
  }

  /**
   * Returns normally if {@code caller} may navigate to {@code url}. The rules are currently the
   * same for every caller.
   *
   * @throws SsrfBlockedException if the URL is not allowed
   */
  public void check(CallerId caller, String url) {
    urlValidator.validate(url);
  }
}
