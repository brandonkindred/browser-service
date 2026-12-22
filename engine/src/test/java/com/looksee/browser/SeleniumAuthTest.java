package com.looksee.browser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.looksee.browser.config.SeleniumCredentials;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.WebDriver;

class SeleniumAuthTest {

  private final List<String> seen = Collections.synchronizedList(new ArrayList<>());
  private HttpServer hub;
  private String url;

  @BeforeEach
  void startFakeHub() throws IOException {
    hub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    hub.createContext(
        "/",
        exchange -> {
          seen.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
          byte[] body =
              ("{\"value\":{\"sessionId\":\"abc\","
                      + "\"capabilities\":{\"browserName\":\"chrome\"}}}")
                  .getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    hub.start();
    url = "http://127.0.0.1:" + hub.getAddress().getPort() + "/wd/hub";
  }

  @AfterEach
  void stop() {
    hub.stop(0);
    SeleniumCredentials.configure(new String[0], new String[0]);
  }

  @Test
  void everyCommandCarriesTheHubToken() throws IOException {
    SeleniumCredentials.configure(new String[] {url}, new String[] {"s3cret"});

    WebDriver driver = BrowserFactory.createDriver("chrome", new URL(url));
    driver.quit();

    String expected =
        "Basic "
            + Base64.getEncoder()
                .encodeToString("selenium:s3cret".getBytes(StandardCharsets.UTF_8));
    assertEquals(List.of(expected, expected), seen);
  }

  @Test
  void hubWithoutTokenGetsNoHeader() throws IOException {
    BrowserFactory.createDriver("chrome", new URL(url)).quit();

    assertEquals(List.of("null", "null"), seen);
  }

  @Test
  void tokenCountMustMatchHubCount() {
    assertThrows(
        IllegalArgumentException.class,
        () -> SeleniumCredentials.configure(new String[] {url}, new String[] {"a", "b"}));
  }
}
