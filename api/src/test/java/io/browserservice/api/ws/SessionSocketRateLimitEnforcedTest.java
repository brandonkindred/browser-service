package io.browserservice.api.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.browserservice.api.service.SessionService;
import io.browserservice.api.testsupport.TestTokens;
import io.quarkus.test.InjectMock;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** An enforced limit: what is refused, and that a refused command does nothing. */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(SessionSocketRateLimitEnforcedTest.Profile.class)
public class SessionSocketRateLimitEnforcedTest extends SessionSocketRateLimitTestBase {

  @InjectMock SessionService sessions;

  @Test
  void commandsOverTheLimitAreRefusedWithoutRunning() throws Exception {
    UUID sessionId = UUID.randomUUID();
    when(sessions.describe(any(), any())).thenThrow(new IllegalStateException("reached"));
    String attach = "\"op\":\"session.attach\",\"params\":{\"session_id\":\"" + sessionId + "\"}";

    // The second answer also shows that the connection stayed open.
    List<String> replies = send(TestTokens.mint("refused"), List.of(attach, attach, attach));

    assertThat(replies.get(0)).doesNotContain("rate_limited");
    assertThat(replies.subList(1, 3))
        .allSatisfy(
            reply ->
                assertThat(reply)
                    .contains("\"code\":\"rate_limited\"")
                    .containsPattern("\"retry_after_seconds\":[1-9]"));
    // Nothing behind the dispatcher saw the refused commands, so no idle clock moved.
    verify(sessions, times(1)).describe(any(), any());
  }

  /** As the report-only profile, with the limit enforced. */
  public static class Profile extends SessionSocketRateLimitTest.Profile {
    @Override
    public Map<String, String> getConfigOverrides() {
      Map<String, String> config = new HashMap<>(super.getConfigOverrides());
      config.put("browserservice.rate-limit.web-socket.enforced", "true");
      return config;
    }
  }
}
