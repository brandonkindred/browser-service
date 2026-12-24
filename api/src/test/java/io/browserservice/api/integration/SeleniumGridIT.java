package io.browserservice.api.integration;

import static io.restassured.RestAssured.given;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;

import com.sun.net.httpserver.HttpServer;
import io.browserservice.api.config.EngineProperties;
import io.browserservice.api.security.DnsResolver;
import io.browserservice.api.security.UrlSafetyValidator;
import io.browserservice.api.testsupport.TestTokens;
import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import jakarta.enterprise.inject.Alternative;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.eclipse.microprofile.config.ConfigProvider;
import org.junit.jupiter.api.Test;
import org.testcontainers.Testcontainers;
import org.testcontainers.containers.BrowserWebDriverContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Drives a real Chrome, in a Selenium standalone container, through create, navigate, screenshot
 * and close. The page is served by this JVM, so nothing is fetched from the internet. Needs Docker.
 */
@QuarkusTest
@QuarkusTestResource(value = OidcWiremockTestResource.class, restrictToAnnotatedClass = true)
@QuarkusTestResource(value = SeleniumGridIT.GridResource.class, restrictToAnnotatedClass = true)
@TestProfile(SeleniumGridIT.GridProfile.class)
class SeleniumGridIT {

  /** The name under which a container reaches ports exposed by the test host. */
  private static final String PAGE_HOST = "host.testcontainers.internal";

  private static final String PAGE_URL_PROPERTY = "test.page.url";

  private static final String PAGE =
      "<html><head><title>grid-it</title></head>"
          + "<body style=\"background:#ff0000\">served-by-selenium-grid-it"
          + "<p data-pair=\"a::b\" data-empty=\"\"></p></body></html>";

  @Test
  void createNavigateScreenshotCloseAgainstRealBrowser() throws IOException {
    // Not injected: CDI would then require the property in every other test's application too.
    String pageUrl = ConfigProvider.getConfig().getValue(PAGE_URL_PROPERTY, String.class);
    String sessionId =
        authorized()
            .contentType(ContentType.JSON)
            .body("{\"browser_type\":\"CHROME\"}")
            .post("/v1/sessions")
            .then()
            .statusCode(201)
            .extract()
            .path("session_id");
    String session = "/v1/sessions/" + sessionId;

    // The URL policy still applies: only the test page's host name is treated specially.
    navigate(session, "http://127.0.0.1/")
        .statusCode(400)
        .body("error.code", equalTo("ssrf_blocked"));

    navigate(session, pageUrl).statusCode(200).body("status", equalTo("LOADED"));

    authorized()
        .get(session + "/source")
        .then()
        .statusCode(200)
        .body("source", containsString("served-by-selenium-grid-it"));

    authorized()
        .contentType(ContentType.JSON)
        .body(Map.of("xpath", "//p"))
        .post(session + "/element/find")
        .then()
        .statusCode(200)
        .body("attributes.data-pair", equalTo("[a::b]"))
        .body("attributes.data-empty", equalTo("[]"));

    byte[] png =
        authorized()
            .contentType(ContentType.JSON)
            .accept("image/png")
            .body("{\"strategy\":\"VIEWPORT\"}")
            .post(session + "/screenshot")
            .then()
            .statusCode(200)
            .contentType("image/png")
            .extract()
            .asByteArray();
    BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
    assertThat(image).isNotNull();
    // The bottom-right corner is clear of the text, so it shows the page's red background.
    assertThat(image.getRGB(image.getWidth() - 30, image.getHeight() - 30) & 0xffffff)
        .isEqualTo(0xff0000);

    authorized().delete(session).then().statusCode(204);
    authorized().get(session).then().statusCode(404);
  }

  private static RequestSpecification authorized() {
    return given().header("Authorization", "Bearer " + TestTokens.mint("selenium-grid-it"));
  }

  private static io.restassured.response.ValidatableResponse navigate(String session, String url) {
    return authorized()
        .contentType(ContentType.JSON)
        .body(Map.of("url", url))
        .post(session + "/navigate")
        .then();
  }

  /** H2, mocked OIDC and, for this test only, a URL policy that can resolve the test page. */
  public static class GridProfile implements QuarkusTestProfile {
    @Override
    public Set<Class<?>> getEnabledAlternatives() {
      return Set.of(TestPageUrlPolicy.class);
    }

    @Override
    public Map<String, String> getConfigOverrides() {
      return Map.ofEntries(
          Map.entry("quarkus.datasource.devservices.enabled", "false"),
          Map.entry("quarkus.datasource.db-kind", "h2"),
          Map.entry(
              "quarkus.datasource.jdbc.url",
              "jdbc:h2:mem:selenium-grid-it;DB_CLOSE_DELAY=-1;MODE=PostgreSQL"),
          Map.entry("quarkus.datasource.username", "sa"),
          Map.entry("quarkus.datasource.password", ""),
          Map.entry("quarkus.flyway.migrate-at-start", "false"),
          Map.entry("quarkus.hibernate-orm.database.generation", "drop-and-create"),
          Map.entry("smallrye.jwt.sign.key.location", "/privateKey.jwk"));
    }
  }

  /**
   * The production URL policy with one difference: {@link #PAGE_HOST}, which only resolves inside a
   * container, is given a public documentation address (RFC 5737). Every other check is unchanged.
   */
  @Alternative
  @Singleton
  public static class TestPageUrlPolicy extends UrlSafetyValidator {
    @Inject
    public TestPageUrlPolicy(EngineProperties props, MeterRegistry meters) {
      super(props, meters, resolver());
    }

    private static DnsResolver resolver() {
      return host ->
          PAGE_HOST.equals(host)
              ? new InetAddress[] {publicAddress()}
              : DnsResolver.system().resolve(host);
    }

    private static InetAddress publicAddress() throws UnknownHostException {
      return InetAddress.getByAddress(new byte[] {(byte) 203, 0, 113, 10});
    }
  }

  /** Serves the test page and runs the Selenium image that Terraform deploys. */
  public static class GridResource implements QuarkusTestResourceLifecycleManager {
    private HttpServer server;
    private BrowserWebDriverContainer<?> chrome;

    @Override
    public Map<String, String> start() {
      try {
        server = HttpServer.create(new InetSocketAddress(0), 0);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
      server.createContext(
          "/",
          exchange -> {
            byte[] body = PAGE.getBytes(UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
              out.write(body);
            }
          });
      server.start();
      int port = server.getAddress().getPort();
      Testcontainers.exposeHostPorts(port);

      chrome =
          new BrowserWebDriverContainer<>(DockerImageName.parse(deployedImage()))
              .withRecordingMode(BrowserWebDriverContainer.VncRecordingMode.SKIP, null)
              .withAccessToHost(true)
              .withStartupTimeout(Duration.ofMinutes(3));
      chrome.start();

      return Map.of(
          "browserservice.selenium.urls",
          chrome.getSeleniumAddress().toString(),
          PAGE_URL_PROPERTY,
          "http://" + PAGE_HOST + ":" + port + "/");
    }

    @Override
    public void stop() {
      if (chrome != null) {
        chrome.stop();
      }
      if (server != null) {
        server.stop(0);
      }
    }

    /** Reads the default of {@code selenium_image}, so this cannot drift from the deployment. */
    private static String deployedImage() {
      Path variables = Path.of("..", "terraform", "variables.tf");
      try {
        Matcher matcher =
            Pattern.compile("variable \"selenium_image\" \\{[^}]*?default\\s*=\\s*\"([^\"]+)\"")
                .matcher(Files.readString(variables));
        if (!matcher.find()) {
          throw new IllegalStateException("No selenium_image default in " + variables);
        }
        return matcher.group(1);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
  }
}
