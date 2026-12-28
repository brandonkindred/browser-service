package io.browserservice.api.audit;

import jakarta.enterprise.context.ApplicationScoped;
import java.util.Optional;
import java.util.regex.Pattern;

/** Turns {@code /wd/hub} commands, which the proxy forwards blindly, into audit events. */
@ApplicationScoped
public class WebDriverAudit {

  private static final Pattern EXECUTE = Pattern.compile("execute(/sync|/async)?");
  private static final Pattern INTERACT =
      Pattern.compile(
          "element/[^/]+/(click|clear|value)|actions|moveto|click|buttondown|buttonup|keys"
              + "|touch/.+|alert/(accept|dismiss|text)|window|cookie(/.+)?|frame(/parent)?");
  private static final Pattern SCREENSHOT = Pattern.compile("screenshot|element/[^/]++/screenshot");
  private static final Pattern NAVIGATION = Pattern.compile("url|back|forward|refresh");

  /** A command worth recording, or empty for reads such as find-element. */
  public record Command(AuditType type, String action) {}

  /** Classifies a session command. {@code subPath} is null for the session itself. */
  public Optional<Command> classify(String method, String subPath) {
    if (subPath == null) {
      return "DELETE".equals(method)
          ? Optional.of(new Command(AuditType.CLOSE, "wd.session.close"))
          : Optional.empty();
    }
    String path = subPath.endsWith("/") ? subPath.substring(0, subPath.length() - 1) : subPath;
    if ("GET".equals(method)) {
      return SCREENSHOT.matcher(path).matches()
          ? Optional.of(new Command(AuditType.SCREENSHOT, "wd.screenshot"))
          : Optional.empty();
    }
    if (NAVIGATION.matcher(path).matches()) {
      return Optional.of(new Command(AuditType.NAVIGATE, "wd." + path));
    }
    if (EXECUTE.matcher(path).matches()) {
      return Optional.of(new Command(AuditType.DOM_ACTION, "wd.execute"));
    }
    if (INTERACT.matcher(path).matches()) {
      // Element ids are random: leave them out of the action name.
      return Optional.of(
          new Command(
              AuditType.DOM_ACTION, "wd." + path.replaceFirst("^element/[^/]+", "element")));
    }
    return Optional.empty();
  }
}
