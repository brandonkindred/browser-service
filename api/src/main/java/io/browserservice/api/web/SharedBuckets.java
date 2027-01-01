package io.browserservice.api.web;

import io.browserservice.api.session.CallerId;
import java.util.OptionalLong;

/** Token buckets shared by every API pod. */
@FunctionalInterface
public interface SharedBuckets {

  /**
   * Takes one token from the caller's shared bucket for {@code surface}.
   *
   * @return 0 if a token was taken, the nanoseconds until one is available if not, or empty if
   *     there is no shared store to ask
   */
  OptionalLong tryConsume(
      RateLimitSurface surface, CallerId caller, long requestsPerMinute, long burst);
}
