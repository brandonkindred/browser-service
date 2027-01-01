package io.browserservice.api.session;

import io.browserservice.api.error.ApiException;
import io.browserservice.api.error.SessionExpiredException;
import io.browserservice.api.error.SessionNotFoundException;
import java.util.UUID;

/** What to tell the owner of a session that closed after it was found to be theirs. */
public final class GoneSessions {

  private GoneSessions() {}

  /** Expired if the store remembers it so, otherwise not found. */
  public static ApiException error(SessionStore store, UUID id) {
    return store.lookup(id) instanceof SessionLookup.Expired expired
        ? new SessionExpiredException(id, expired.reason().wireValue())
        : new SessionNotFoundException(id);
  }
}
