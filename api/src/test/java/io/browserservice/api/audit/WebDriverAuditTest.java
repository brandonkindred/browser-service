package io.browserservice.api.audit;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class WebDriverAuditTest {

  private final WebDriverAudit audit = new WebDriverAudit(new ObjectMapper());

  private String classify(String method, String subPath) {
    return audit.classify(method, subPath).map(c -> c.type() + " " + c.action()).orElse("-");
  }

  @Test
  void classifiesCommandsThatChangeOrCaptureThePage() {
    assertThat(classify("DELETE", null)).isEqualTo("CLOSE wd.session.close");
    assertThat(classify("POST", "url")).isEqualTo("NAVIGATE wd.url");
    assertThat(classify("POST", "back")).isEqualTo("NAVIGATE wd.back");
    assertThat(classify("POST", "element/abc/click")).isEqualTo("DOM_ACTION wd.element/click");
    assertThat(classify("POST", "execute/sync")).isEqualTo("DOM_ACTION wd.execute");
    assertThat(classify("DELETE", "cookie/sid")).isEqualTo("DOM_ACTION wd.cookie/sid");
    assertThat(classify("GET", "screenshot")).isEqualTo("SCREENSHOT wd.screenshot");
    assertThat(classify("GET", "element/abc/screenshot")).isEqualTo("SCREENSHOT wd.screenshot");
  }

  @Test
  void ignoresReads() {
    assertThat(classify("GET", "url")).isEqualTo("-");
    assertThat(classify("GET", null)).isEqualTo("-");
    assertThat(classify("POST", "element")).isEqualTo("-");
    assertThat(classify("POST", "elements")).isEqualTo("-");
  }

  @Test
  void readsTheNavigationUrl() {
    assertThat(
            audit.navigationUrl(
                "{\"url\":\"https://example.com\"}".getBytes(StandardCharsets.UTF_8)))
        .isEqualTo("https://example.com");
    assertThat(audit.navigationUrl("nope".getBytes(StandardCharsets.UTF_8))).isNull();
    assertThat(audit.navigationUrl(null)).isNull();
  }
}
