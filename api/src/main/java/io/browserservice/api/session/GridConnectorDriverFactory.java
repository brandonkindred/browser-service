package io.browserservice.api.session;

import com.looksee.browser.Browser;
import com.looksee.browser.GridConnector;
import com.looksee.browser.MobileDevice;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.error.ErrorMapper;
import io.browserservice.api.error.UpstreamUnavailableException;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import jakarta.inject.Singleton;

/**
 * Creates drivers through the {@link GridConnector}, choosing the server for each one: the
 * BrowserStack hub if BrowserStack is in use, otherwise the configured Selenium or Appium URLs in
 * turn.
 */
@Singleton
public class GridConnectorDriverFactory implements DriverFactory {

  private static final Logger log = LoggerFactory.getLogger(GridConnectorDriverFactory.class);

  private final GridConnector connector;
  private final Servers selenium;
  private final Servers appium;

  /** Takes the server URLs from configuration. */
  public GridConnectorDriverFactory(GridConnector connector, EngineProperties props) {
    this.connector = connector;
    EngineProperties.BrowserStackProps browserStack = props.browserstack();
    this.selenium =
        browserStack.inUse()
            ? new Servers("BrowserStack", browserStack.hubUrl())
            : new Servers("Selenium", props.selenium().urls());
    this.appium = browserStack.inUse() ? selenium : new Servers("Appium", props.appium().urls());
  }

  @Override
  public Browser createDesktop(BrowserType type) {
    try {
      // Types a Selenium hub cannot serve are rejected by the connector, so they take no turn.
      boolean takesTurn = type == BrowserType.CHROME || type == BrowserType.FIREFOX;
      return connector.createBrowser(type, takesTurn ? selenium.next() : selenium.peek());
    } catch (Throwable e) {
      throw unavailable("desktop", e);
    }
  }

  @Override
  public MobileDevice createMobile(BrowserType type) {
    try {
      return connector.createMobileDevice(type, appium.next());
    } catch (Throwable e) {
      throw unavailable("mobile", e);
    }
  }

  // WebDriver messages go on to describe the host and JVM, which clients should not see.
  private static UpstreamUnavailableException unavailable(String kind, Throwable e) {
    log.warn("could not allocate {} session", kind, e);
    return new UpstreamUnavailableException(
        "could not allocate " + kind + " session: " + ErrorMapper.safeMessage(e), e);
  }

  /** The URLs of one kind of server, handed out round-robin. */
  private static final class Servers {

    private final String kind;
    private final String[] urls;
    private final AtomicInteger turn = new AtomicInteger();

    Servers(String kind, String commaSeparated) {
      this.kind = kind;
      this.urls =
          commaSeparated == null || commaSeparated.isBlank()
              ? new String[0]
              : commaSeparated.split("\\s*,\\s*");
    }

    URL next() throws MalformedURLException {
      return url(turn.getAndIncrement());
    }

    URL peek() throws MalformedURLException {
      return url(turn.get());
    }

    // URI.toURL would reject some credentials in a URL that this constructor accepts.
    @SuppressWarnings("deprecation")
    private URL url(int index) throws MalformedURLException {
      if (urls.length == 0) {
        throw new IllegalStateException(
            "No "
                + kind
                + " URLs configured. Set browserservice."
                + kind.toLowerCase(Locale.ROOT)
                + ".urls.");
      }
      return new URL(urls[Math.floorMod(index, urls.length)]);
    }
  }
}
