package io.browserservice.api.webdriver;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.browserservice.api.error.ValidationFailedException;
import java.io.IOException;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Limits what a {@code /wd/hub} client may ask of the browser on a shared Selenium replica.
 *
 * <p>One replica serves one session after another, for any tenant. Client-chosen browser switches
 * can break that separation: {@code --user-data-dir} hands the next session this one's cookies, and
 * the {@code --*-cmd-prefix} switches run commands on the replica. So only listed options and
 * switches are accepted, and the body is rewritten from the parsed tree, which leaves no duplicate
 * key for the grid to read differently.
 */
final class CapabilityGuard {

  private static final Set<String> CHROME_KEYS = Set.of("goog:chromeoptions", "ms:edgeoptions");

  private static final Set<String> CHROME_OPTIONS =
      Set.of(
          "args",
          "excludeSwitches",
          "extensions",
          "mobileEmulation",
          "perfLoggingPrefs",
          "prefs",
          "w3c");

  private static final Set<String> FIREFOX_OPTIONS = Set.of("args", "log", "prefs");

  // Excluding any other switch could stop ChromeDriver giving the session its own profile.
  private static final Set<String> EXCLUDABLE = Set.of("enable-automation", "enable-logging");

  private static final Set<String> SWITCHES =
      Set.of(
          "allow-running-insecure-content",
          "autoplay-policy",
          "blink-settings",
          "disable-background-networking",
          "disable-background-timer-throttling",
          "disable-backgrounding-occluded-windows",
          "disable-blink-features",
          "disable-dev-shm-usage",
          "disable-extensions",
          "disable-features",
          "disable-gpu",
          "disable-infobars",
          "disable-notifications",
          "disable-popup-blocking",
          "disable-renderer-backgrounding",
          "disable-translate",
          "enable-automation",
          "enable-features",
          "force-device-scale-factor",
          "headless",
          "height",
          "hide-scrollbars",
          "high-dpi-support",
          "ignore-certificate-errors",
          "incognito",
          "kiosk",
          "lang",
          "mute-audio",
          "no-default-browser-check",
          "no-first-run",
          "remote-allow-origins",
          "start-maximized",
          "user-agent",
          "width",
          "window-position",
          "window-size");

  private final ObjectMapper mapper = new ObjectMapper();

  /** Returns the new-session body to forward, or rejects it. */
  // The parser's message can echo the body, which may hold credentials.
  @SuppressWarnings("PMD.PreserveStackTrace")
  byte[] sanitize(byte[] body) {
    if (body == null || body.length == 0) {
      return body;
    }
    try {
      JsonNode root = mapper.readTree(body);
      check(root);
      return mapper.writeValueAsBytes(root);
    } catch (JsonProcessingException e) {
      throw new ValidationFailedException("new session body is not valid JSON");
    } catch (IOException e) {
      throw new ValidationFailedException("new session body could not be read");
    }
  }

  // Capabilities sit at several depths (alwaysMatch, firstMatch[], legacy desiredCapabilities), so
  // vendor options are checked wherever they appear.
  private void check(JsonNode node) {
    if (node.isArray()) {
      node.forEach(this::check);
      return;
    }
    Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
    while (fields.hasNext()) {
      Map.Entry<String, JsonNode> field = fields.next();
      String key = field.getKey().toLowerCase(Locale.ROOT);
      if (CHROME_KEYS.contains(key) || "chromeoptions".equals(key)) {
        checkOptions(field.getValue(), CHROME_OPTIONS);
      } else if ("moz:firefoxoptions".equals(key)) {
        checkOptions(field.getValue(), FIREFOX_OPTIONS);
      } else {
        check(field.getValue());
      }
    }
  }

  private static void checkOptions(JsonNode options, Set<String> allowed) {
    Iterator<Map.Entry<String, JsonNode>> fields = options.fields();
    while (fields.hasNext()) {
      Map.Entry<String, JsonNode> field = fields.next();
      String name = field.getKey();
      JsonNode value = field.getValue();
      if (!allowed.contains(name)) {
        throw refused("option " + name);
      }
      if ("args".equals(name)) {
        value.forEach(arg -> requireListed(arg.asText(), SWITCHES));
      } else if ("excludeSwitches".equals(name)) {
        value.forEach(arg -> requireListed(arg.asText(), EXCLUDABLE));
      } else if ("extensions".equals(name) && !value.isEmpty()) {
        // Selenium clients always send the key; only an empty list is harmless.
        throw refused("browser extensions");
      }
    }
  }

  // Chrome reads "--name", "-name" and (from ChromeDriver) "name" alike.
  private static void requireListed(String arg, Set<String> allowed) {
    int equals = arg.indexOf('=');
    String name = (equals < 0 ? arg : arg.substring(0, equals)).replaceFirst("^-{1,2}", "");
    if (!allowed.contains(name)) {
      throw refused("browser switch " + name);
    }
  }

  private static ValidationFailedException refused(String what) {
    return new ValidationFailedException("not allowed on a shared browser: " + what);
  }
}
