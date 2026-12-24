package io.browserservice.api.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mockConstruction;

import com.looksee.browser.GridConnector;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;

class EngineConfigTest {

  private static EngineProperties props(
      int seleniumConnectMs, boolean browserStack, String hubUrl) {
    return new EngineProperties(
        new EngineProperties.SessionProps(300, 1800, 20, 5000),
        new EngineProperties.SeleniumProps(
            "http://a/wd/hub, http://b/wd/hub", seleniumConnectMs, 30000, 2, true, 7),
        new EngineProperties.AppiumProps("http://c/wd/hub", "ANDROID", "Pixel 7", 60000, 300000, 3),
        new EngineProperties.BrowserStackProps(
            browserStack,
            hubUrl,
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
            20000,
            90000),
        new EngineProperties.WebSocketProps(
            32, 300, 64, 10000, true, 250, true, 1000, true, 2000, 50, 16777216),
        new EngineProperties.SecurityProps(java.util.List.of()));
  }

  private static GridConnector.Settings connectorSettings(EngineProperties props) {
    List<Object> args = new ArrayList<>();
    try (MockedConstruction<GridConnector> connectors =
        mockConstruction(
            GridConnector.class, (mock, context) -> args.addAll(context.arguments()))) {
      new EngineConfig(props).gridConnector();
    }
    return (GridConnector.Settings) args.get(0);
  }

  @Test
  void connectorTakesItsTimeoutsFromConfiguration() {
    GridConnector.Settings settings = connectorSettings(props(10000, false, ""));

    assertThat(settings.seleniumConnectTimeout()).isEqualTo(Duration.ofSeconds(10));
    assertThat(settings.seleniumReadTimeout()).isEqualTo(Duration.ofSeconds(30));
    assertThat(settings.appiumConnectTimeout()).isEqualTo(Duration.ofSeconds(60));
    assertThat(settings.appiumReadTimeout()).isEqualTo(Duration.ofSeconds(300));
    assertThat(settings.browserStack()).isNull();
  }

  @Test
  void browserStackIsUsedOnlyWhenEnabledWithHubUrl() {
    String hub = "https://hub.browserstack.com/wd/hub";

    assertThat(connectorSettings(props(1000, true, hub)).browserStack())
        .satisfies(
            bs -> {
              assertThat(bs.getUsername()).isEqualTo("user");
              assertThat(bs.getReadTimeout()).isEqualTo(90000);
            });
    assertThat(connectorSettings(props(1000, false, hub)).browserStack()).isNull();
    assertThat(connectorSettings(props(1000, true, "")).browserStack()).isNull();
  }

  @Test
  void nonPositiveTimeoutIsRejected() {
    EngineConfig cfg = new EngineConfig(props(0, false, ""));

    assertThatThrownBy(cfg::gridConnector).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void buildsPropertyBeans() {
    EngineConfig cfg = new EngineConfig(props(10000, false, ""));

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
}
