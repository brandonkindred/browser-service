package io.browserservice.api.webdriver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.browserservice.api.error.ValidationFailedException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CapabilityGuardTest {

  private final CapabilityGuard guard = new CapabilityGuard();

  private String sanitize(String json) {
    return new String(
        guard.sanitize(json.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8);
  }

  private static String chrome(String options) {
    return "{\"capabilities\":{\"firstMatch\":[{\"goog:chromeOptions\":" + options + "}]}}";
  }

  @Test
  void forwardsWhatSeleniumClientsNormallySend() {
    String body =
        chrome(
            "{\"args\":[\"--headless=new\",\"window-size=1920,1080\",\"user-agent=Bot\"],"
                + "\"extensions\":[],\"excludeSwitches\":[\"enable-automation\"],\"prefs\":{}}");

    assertThat(sanitize(body)).isEqualTo(body);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"args\":[\"--user-data-dir=/tmp/shared\"]}",
        "{\"args\":[\"-user-data-dir=/tmp/shared\"]}",
        "{\"args\":[\"user-data-dir=/tmp/shared\"]}",
        "{\"args\":[\"--no-sandbox\"]}",
        "{\"args\":[\"--renderer-cmd-prefix=/bin/sh\"]}",
        "{\"args\":[\"--remote-debugging-port=9222\"]}",
        "{\"excludeSwitches\":[\"user-data-dir\"]}",
        "{\"binary\":\"/bin/sh\"}",
        "{\"debuggerAddress\":\"localhost:9222\"}",
        "{\"detach\":true}",
        "{\"extensions\":[\"Q3Iy\"]}"
      })
  void refusesOptionsThatReachBeyondTheSession(String options) {
    assertThatThrownBy(() -> sanitize(chrome(options)))
        .isInstanceOf(ValidationFailedException.class);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"capabilities\":{\"alwaysMatch\":{\"goog:chromeOptions\":{\"binary\":\"x\"}}}}",
        "{\"desiredCapabilities\":{\"chromeOptions\":{\"binary\":\"x\"}}}",
        "{\"capabilities\":{\"alwaysMatch\":{\"ms:edgeOptions\":{\"binary\":\"x\"}}}}",
        "{\"capabilities\":{\"alwaysMatch\":{\"moz:firefoxOptions\":{\"profile\":\"UEs=\"}}}}",
        "not json"
      })
  void checksEveryPlaceOptionsCanHide(String body) {
    assertThatThrownBy(() -> sanitize(body)).isInstanceOf(ValidationFailedException.class);
  }

  @Test
  void forwardsOnlyWhatWasChecked() {
    // A parser that kept the first of two duplicate keys would otherwise see the unchecked one.
    String body = chrome("{\"args\":[\"--user-data-dir=/x\"],\"args\":[\"--headless\"]}");

    assertThat(sanitize(body)).doesNotContain("user-data-dir");
  }
}
