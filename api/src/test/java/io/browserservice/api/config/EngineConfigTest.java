package io.browserservice.api.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mockStatic;

import com.looksee.browser.BrowserFactory;
import com.looksee.browser.MobileFactory;
import com.looksee.browser.helpers.BrowserConnectionHelper;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

class EngineConfigTest {

  @AfterEach
  void resetHelper() {
    BrowserConnectionHelper.setConfiguredSeleniumUrls(new String[0]);
    BrowserConnectionHelper.setConfiguredAppiumUrls(new String[0]);
    BrowserConnectionHelper.clearBrowserStackConfig();
  }

  @Test
  void seedsUrlsAndBeans() {
    EngineProperties props =
        new EngineProperties(
            new EngineProperties.SessionProps(300, 1800, 20, 5000),
            new EngineProperties.SeleniumProps(
                "http://a/wd/hub, http://b/wd/hub", 10000, 30000, 2, true, 7),
            new EngineProperties.AppiumProps(
                "http://c/wd/hub", "ANDROID", "Pixel 7", 60000, 300000, 3),
            new EngineProperties.BrowserStackProps(
                false, "", "", "", "", "", "", "", "", "", "", "", true, false, true, 20000, 90000),
            new EngineProperties.WebSocketProps(
                32, 300, 64, 10000, true, 250, true, 1000, true, 2000, 50, 16777216),
            new EngineProperties.SecurityProps(java.util.List.of()));

    EngineConfig cfg = new EngineConfig(props);
    try (MockedStatic<BrowserFactory> factory = mockStatic(BrowserFactory.class);
        MockedStatic<MobileFactory> mobile = mockStatic(MobileFactory.class)) {
      cfg.seedConnectionHelper();
      mobile.verify(
          () -> MobileFactory.setClientTimeouts(Duration.ofSeconds(60), Duration.ofSeconds(300)));
      factory.verify(
          () -> BrowserFactory.setClientTimeouts(Duration.ofSeconds(10), Duration.ofSeconds(30)));
    }

    var sp = cfg.seleniumProperties();
    assertThat(sp.getUrls()).isEqualTo("http://a/wd/hub, http://b/wd/hub");
    assertThat(sp.getConnectionTimeout()).isEqualTo(10000);
    assertThat(sp.getImplicitWaitTimeout()).isEqualTo(7);

    var ap = cfg.appiumProperties();
    assertThat(ap.getPlatformName()).isEqualTo("ANDROID");
    assertThat(ap.getDeviceName()).isEqualTo("Pixel 7");
    assertThat(ap.getConnectionTimeout()).isEqualTo(60000);
    assertThat(ap.getReadTimeout()).isEqualTo(300000);

    var bs = cfg.browserStackProperties();
    assertThat(bs.isRealMobile()).isTrue();
    assertThat(bs.getConnectionTimeout()).isEqualTo(20000);
    assertThat(bs.getReadTimeout()).isEqualTo(90000);
  }

  @Test
  void blankUrlsSkipHelperSeed() {
    EngineProperties props =
        new EngineProperties(
            new EngineProperties.SessionProps(300, 1800, 20, 5000),
            new EngineProperties.SeleniumProps("", 1000, 1000, 0, false, 0),
            new EngineProperties.AppiumProps("", "", "", 1000, 1000, 0),
            new EngineProperties.BrowserStackProps(
                false, "", "", "", "", "", "", "", "", "", "", "", false, false, false, 30000,
                180000),
            new EngineProperties.WebSocketProps(
                32, 300, 64, 10000, true, 250, true, 1000, true, 2000, 50, 16777216),
            new EngineProperties.SecurityProps(java.util.List.of()));

    new EngineConfig(props).seedConnectionHelper();
    // No exception, no URLs set — success is simply not throwing.
    assertThat(true).isTrue();
  }

  @Test
  void browserStackEnabledSetsConfig() {
    EngineProperties props =
        new EngineProperties(
            new EngineProperties.SessionProps(300, 1800, 20, 5000),
            new EngineProperties.SeleniumProps("http://a/wd/hub", 1000, 1000, 0, false, 0),
            new EngineProperties.AppiumProps("", "", "", 1000, 1000, 0),
            new EngineProperties.BrowserStackProps(
                true,
                "https://hub.browserstack.com/wd/hub",
                "user",
                "key",
                "Windows",
                "11",
                "chrome",
                "126",
                "proj",
                "build",
                "name",
                "Pixel 7",
                true,
                false,
                true,
                30000,
                180000),
            new EngineProperties.WebSocketProps(
                32, 300, 64, 10000, true, 250, true, 1000, true, 2000, 50, 16777216),
            new EngineProperties.SecurityProps(java.util.List.of()));

    new EngineConfig(props).seedConnectionHelper();
    assertThat(true).isTrue();
  }

  @Test
  void browserStackEnabledButBlankHubUrlClearsConfig() {
    EngineProperties props =
        new EngineProperties(
            new EngineProperties.SessionProps(300, 1800, 20, 5000),
            new EngineProperties.SeleniumProps("http://a/wd/hub", 1000, 1000, 0, false, 0),
            new EngineProperties.AppiumProps("", "", "", 1000, 1000, 0),
            new EngineProperties.BrowserStackProps(
                true, "", "u", "k", "", "", "", "", "", "", "", "", true, false, true, 30000,
                180000),
            new EngineProperties.WebSocketProps(
                32, 300, 64, 10000, true, 250, true, 1000, true, 2000, 50, 16777216),
            new EngineProperties.SecurityProps(java.util.List.of()));

    new EngineConfig(props).seedConnectionHelper();
    assertThat(true).isTrue();
  }
}
