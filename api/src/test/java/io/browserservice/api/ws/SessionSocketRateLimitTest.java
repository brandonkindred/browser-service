package io.browserservice.api.ws;

import static org.assertj.core.api.Assertions.assertThat;

import io.browserservice.api.testsupport.TestTokens;
import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import jakarta.inject.Inject;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** What a caller that sends more WebSocket commands than its limit sees. */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(SessionSocketRateLimitTest.Profile.class)
public class SessionSocketRateLimitTest extends SessionSocketRateLimitTestBase {

  @Inject MeterRegistry meters;

  @Test
  void commandsOverTheLimitAreStillDispatched() throws Exception {
    List<String> replies =
        send(
            TestTokens.mint("over-the-limit"), Collections.nCopies(3, "\"op\":\"does.not.exist\""));

    assertThat(replies).allSatisfy(reply -> assertThat(reply).contains("unknown_op"));
    assertThat(
            meters
                .counter(
                    "bs_ws_rate_limit_exceeded",
                    "caller",
                    TestTokens.DEFAULT_TENANT + ":over-the-limit")
                .count())
        .isEqualTo(2.0);
  }

  /** H2, mocked OIDC, and a WebSocket limit of one command. */
  public static class Profile implements QuarkusTestProfile {
    @Override
    public Map<String, String> getConfigOverrides() {
      Map<String, String> config = new HashMap<>();
      config.put("quarkus.datasource.devservices.enabled", "false");
      config.put("quarkus.datasource.db-kind", "h2");
      config.put(
          "quarkus.datasource.jdbc.url",
          "jdbc:h2:mem:ws-rate-limit;DB_CLOSE_DELAY=-1;MODE=PostgreSQL");
      config.put("quarkus.datasource.username", "sa");
      config.put("quarkus.datasource.password", "");
      config.put("quarkus.flyway.migrate-at-start", "false");
      config.put("quarkus.hibernate-orm.database.generation", "drop-and-create");
      config.put("browserservice.selenium.urls", "http://localhost:4444/wd/hub");
      config.put("smallrye.jwt.sign.key.location", "/privateKey.jwk");
      config.put("browserservice.rate-limit.web-socket.requests-per-minute", "1");
      config.put("browserservice.rate-limit.web-socket.burst", "1");
      return config;
    }
  }
}
