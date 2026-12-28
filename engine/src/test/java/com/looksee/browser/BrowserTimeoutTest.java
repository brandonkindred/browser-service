package com.looksee.browser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.looksee.browser.config.SeleniumCredentials;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URL;
import java.time.Duration;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openqa.selenium.remote.http.ClientConfig;

class BrowserTimeoutTest {

  private static final Duration CONNECT = Duration.ofSeconds(2);
  private static final Duration READ = Duration.ofSeconds(1);

  private static ClientConfig timeouts() {
    return ClientConfig.defaultConfig().connectionTimeout(CONNECT).readTimeout(READ);
  }

  private static SeleniumCredentials credentials(String url, boolean withCredentials) {
    return withCredentials
        ? new SeleniumCredentials(new String[] {url}, new String[] {"s3cret"})
        : SeleniumCredentials.none();
  }

  @ParameterizedTest
  @CsvSource({"false", "true"})
  void configuredTimeoutsReachTheClient(boolean withCredentials) throws IOException {
    String url = "http://127.0.0.1:4444/wd/hub";

    ClientConfig config =
        BrowserFactory.clientConfig(new URL(url), timeouts(), credentials(url, withCredentials));

    assertEquals(CONNECT, config.connectionTimeout());
    assertEquals(READ, config.readTimeout());
  }

  @ParameterizedTest
  @CsvSource({"chrome,false", "chrome,true", "firefox,false", "firefox,true"})
  void silentHubFailsAtTheReadTimeout(String browser, boolean withCredentials) throws IOException {
    // Never accepted: the OS completes the handshake, then nothing answers.
    try (ServerSocket silent = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))) {
      String url = "http://127.0.0.1:" + silent.getLocalPort() + "/wd/hub";
      SeleniumCredentials credentials = credentials(url, withCredentials);

      long start = System.nanoTime();
      assertTimeoutPreemptively(
          Duration.ofSeconds(20),
          () ->
              assertThrows(
                  Exception.class,
                  () ->
                      BrowserFactory.createDriver(browser, new URL(url), timeouts(), credentials)));
      Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

      assertTrue(elapsed.compareTo(READ) >= 0, "failed early: " + elapsed);
      assertTrue(elapsed.compareTo(READ.multipliedBy(3)) < 0, "failed late: " + elapsed);
    }
  }
}
