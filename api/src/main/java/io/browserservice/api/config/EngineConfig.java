package io.browserservice.api.config;

import com.looksee.browser.GridConnector;
import com.looksee.browser.config.AppiumProperties;
import com.looksee.browser.config.BrowserStackProperties;
import com.looksee.browser.config.SeleniumProperties;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import java.time.Duration;

@ApplicationScoped
public class EngineConfig {

  private final EngineProperties props;

  public EngineConfig(EngineProperties props) {
    this.props = props;
  }

  @Produces
  @Singleton
  @Named
  public SeleniumProperties seleniumProperties() {
    var sp = new SeleniumProperties();
    sp.setUrls(props.selenium().urls());
    sp.setConnectionTimeout(props.selenium().connectTimeoutMs());
    sp.setMaxRetries(props.selenium().maxRetries());
    sp.setImplicitWaitEnabled(props.selenium().implicitWaitEnabled());
    sp.setImplicitWaitTimeout(props.selenium().implicitWaitSeconds());
    return sp;
  }

  @Produces
  @Singleton
  @Named
  public AppiumProperties appiumProperties() {
    var ap = new AppiumProperties();
    ap.setUrls(props.appium().urls());
    ap.setPlatformName(props.appium().platform());
    ap.setDeviceName(props.appium().deviceName());
    ap.setConnectionTimeout(props.appium().connectTimeoutMs());
    ap.setReadTimeout(props.appium().readTimeoutMs());
    ap.setMaxRetries(props.appium().maxRetries());
    return ap;
  }

  @Produces
  @Singleton
  @Named
  public BrowserStackProperties browserStackProperties() {
    var bs = new BrowserStackProperties();
    bs.setUsername(props.browserstack().username());
    bs.setAccessKey(props.browserstack().accessKey());
    bs.setOs(props.browserstack().os());
    bs.setOsVersion(props.browserstack().osVersion());
    bs.setBrowser(props.browserstack().browser());
    bs.setBrowserVersion(props.browserstack().browserVersion());
    bs.setProject(props.browserstack().project());
    bs.setBuild(props.browserstack().build());
    bs.setName(props.browserstack().name());
    bs.setDeviceName(props.browserstack().deviceName());
    bs.setRealMobile(props.browserstack().realMobile());
    bs.setLocal(props.browserstack().local());
    bs.setDebug(props.browserstack().debug());
    bs.setConnectionTimeout(props.browserstack().connectTimeoutMs());
    bs.setReadTimeout(props.browserstack().readTimeoutMs());
    return bs;
  }

  @Produces
  @Singleton
  @Named
  public GridConnector gridConnector() {
    return new GridConnector(
        new GridConnector.Settings(
            Duration.ofMillis(props.selenium().connectTimeoutMs()),
            Duration.ofMillis(props.selenium().readTimeoutMs()),
            Duration.ofMillis(props.appium().connectTimeoutMs()),
            Duration.ofMillis(props.appium().readTimeoutMs()),
            props.browserstack().inUse() ? browserStackProperties() : null));
  }

  /**
   * Creates the connector at startup, so that a bad timeout stops the application there. Quarkus
   * otherwise creates beans on first use.
   */
  void onStart(@Observes StartupEvent event, GridConnector connector) {
    // Nothing to do: injecting the connector is what creates it.
  }
}
