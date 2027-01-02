package io.browserservice.api.session;

import io.browserservice.api.session.SessionRecord.ExpiryReason;

/** How {@link SessionReaper} closes a {@code /wd/hub} session, whose browser is on the grid. */
@FunctionalInterface
public interface ProxySessionCloser {

  /**
   * Deletes the browser of an expired session, then closes the session. A session whose delete the
   * grid does not confirm stays registered, with its permit, for a later try. Must not throw.
   *
   * @return whether this call closed the session
   */
  boolean expire(ManagedSession session, ExpiryReason reason);
}
