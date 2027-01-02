package io.browserservice.api.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SurfaceTest {

  @Test
  void readsTheSurfaceFromThePath() {
    assertThat(Surface.of("/v1")).contains(Surface.REST);
    assertThat(Surface.of("v1/sessions")).contains(Surface.REST);
    assertThat(Surface.of("/wd/hub/session")).contains(Surface.WEB_DRIVER);
    assertThat(Surface.of("wd/hub")).contains(Surface.WEB_DRIVER);
    assertThat(Surface.of("/v10/sessions")).isEmpty();
    assertThat(Surface.of("/wd/hubris")).isEmpty();
    assertThat(Surface.of("/q/health")).isEmpty();
    assertThat(Surface.of(null)).isEmpty();
  }
}
