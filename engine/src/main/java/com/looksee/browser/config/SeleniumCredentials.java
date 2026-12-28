package com.looksee.browser.config;

import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Per-hub credentials for Selenium endpoints that sit behind an authenticating reverse proxy. Hubs
 * are matched by URL authority ({@code host[:port]}); a hub with no entry is called without
 * credentials. Instances are immutable.
 */
public final class SeleniumCredentials {

  /** Basic-auth user name the reverse proxy expects. */
  public static final String USERNAME = "selenium";

  private final Map<String, String> headers;

  /**
   * Pairs hubs with their tokens. {@code tokens[i]} belongs to {@code hubUrls[i]}; no tokens means
   * no authentication.
   *
   * @throws IllegalArgumentException if tokens are given but do not pair up with the URLs
   */
  public SeleniumCredentials(String[] hubUrls, String[] tokens) {
    if (tokens.length != 0 && tokens.length != hubUrls.length) {
      throw new IllegalArgumentException(
          "Expected one Selenium token per hub URL: "
              + hubUrls.length
              + " URLs, "
              + tokens.length
              + " tokens");
    }
    Map<String, String> byAuthority = new HashMap<>();
    for (int i = 0; i < tokens.length; i++) {
      String pair = USERNAME + ":" + tokens[i];
      byAuthority.put(
          key(URI.create(hubUrls[i]).getRawAuthority()),
          "Basic " + Base64.getEncoder().encodeToString(pair.getBytes(StandardCharsets.UTF_8)));
    }
    this.headers = Map.copyOf(byAuthority);
  }

  /** Credentials for no hub at all. */
  public static SeleniumCredentials none() {
    return new SeleniumCredentials(new String[0], new String[0]);
  }

  /** The {@code Authorization} header value for a hub, if it has one. */
  public Optional<String> authorizationFor(URI hub) {
    return Optional.ofNullable(headers.get(key(hub.getRawAuthority())));
  }

  /** The {@code Authorization} header value for a hub, if it has one. */
  public Optional<String> authorizationFor(URL hub) {
    return Optional.ofNullable(headers.get(key(hub.getAuthority())));
  }

  private static String key(String authority) {
    return String.valueOf(authority).toLowerCase(Locale.ROOT);
  }
}
