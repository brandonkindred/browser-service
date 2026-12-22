package io.browserservice.api.audit;

import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Picks the client address out of {@code X-Forwarded-For}. Clients can prepend any entries they
 * like, so only the position written by the trusted proxies counts: the entry {@code
 * trustedProxyHops} from the end.
 */
@ApplicationScoped
public class ClientAddress {

  private final int trustedProxyHops;

  /** Reads the trusted hop count from configuration. */
  public ClientAddress(
      @ConfigProperty(name = "browserservice.audit.trusted-proxy-hops", defaultValue = "1")
          int trustedProxyHops) {
    // Below 1 there is no trusted entry: use the last one, never a client-supplied one.
    this.trustedProxyHops = Math.max(1, trustedProxyHops);
  }

  /** Returns the client address, or {@code peer} when the header is absent or too short. */
  public String resolve(String forwardedFor, String peer) {
    if (forwardedFor == null || forwardedFor.isBlank()) {
      return peer;
    }
    String[] entries = forwardedFor.split(",");
    if (entries.length < trustedProxyHops) {
      return peer;
    }
    return entries[entries.length - trustedProxyHops].trim();
  }
}
