package io.browserservice.api.web;

/** The surfaces that are limited. Each draws from its own bucket for a caller. */
public enum RateLimitSurface {
  REST(""),
  WEB_SOCKET("ws:");

  private final String keySpace;

  RateLimitSurface(String keySpace) {
    this.keySpace = keySpace;
  }

  // REST's is empty so that its buckets in Redis carry on as they were.
  String redisPrefix() {
    return keySpace;
  }
}
