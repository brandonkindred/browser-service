package io.browserservice.api.session;

import com.looksee.browser.Browser;
import com.looksee.browser.GridConnector;
import com.looksee.browser.enums.BrowserType;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.error.ErrorMapper;
import io.browserservice.api.error.UpstreamUnavailableException;
import jakarta.inject.Singleton;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Creates drivers through the {@link GridConnector}, choosing the server for each one. Desktop
 * browsers go to the BrowserStack hub if BrowserStack is in use, otherwise to a replica leased from
 * the {@link GridPool}. Mobile sessions go to the BrowserStack hub or the Appium URLs in turn, and
 * never occupy a Selenium replica.
 */
@Singleton
public class GridConnectorDriverFactory implements DriverFactory {

  private static final Logger log = LoggerFactory.getLogger(GridConnectorDriverFactory.class);

  private final GridConnector connector;
  private final GridPool pool;
  private final Servers browserStackHub; // null if BrowserStack is not in use
  private final Servers appium;

  /** Takes the BrowserStack and Appium URLs from configuration. */
  public GridConnectorDriverFactory(
      GridConnector connector, EngineProperties props, GridPool pool) {
    this.connector = connector;
    this.pool = pool;
    EngineProperties.BrowserStackProps browserStack = props.browserstack();
    this.browserStackHub =
        browserStack.inUse() ? new Servers("BrowserStack", browserStack.hubUrl()) : null;
    this.appium =
        browserStack.inUse() ? browserStackHub : new Servers("Appium", props.appium().urls());
  }

  @Override
  public StartedDriver create(BrowserType type) {
    return type.isMobile() ? createMobile(type) : createDesktop(type);
  }

  private StartedDriver createDesktop(BrowserType type) {
    if (browserStackHub != null) {
      try {
        return StartedDriver.unleased(connector.createBrowser(type, browserStackHub.next()));
      } catch (Throwable e) {
        throw unavailable("desktop", e);
      }
    }
    // Acquired outside the try below, so that a full pool stays 503 grid_exhausted.
    GridPool.Lease lease = acquireLease();
    boolean created = false;
    try {
      // A type that a Selenium hub cannot serve is rejected by the connector, and the lease freed.
      Browser browser = connector.createBrowser(type, toUrl(lease.url()));
      created = true;
      return StartedDriver.of(browser, lease::release);
    } catch (Throwable e) {
      throw unavailable("desktop", e);
    } finally {
      if (!created) {
        lease.release();
      }
    }
  }

  private GridPool.Lease acquireLease() {
    try {
      return pool.acquire();
    } catch (IllegalStateException e) {
      // No replicas configured.
      throw unavailable("desktop", e);
    }
  }

  private StartedDriver createMobile(BrowserType type) {
    try {
      return StartedDriver.unleased(connector.createMobileDevice(type, appium.next()));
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
      if (urls.length == 0) {
        throw new IllegalStateException(
            "No "
                + kind
                + " URLs configured. Set browserservice."
                + kind.toLowerCase(Locale.ROOT)
                + ".urls.");
      }
      return toUrl(urls[Math.floorMod(turn.getAndIncrement(), urls.length)]);
    }
  }

  // URI.toURL would reject some credentials in a URL that this constructor accepts.
  @SuppressWarnings("deprecation")
  private static URL toUrl(String url) throws MalformedURLException {
    return new URL(url);
  }
}
