package io.browserservice.api.ws;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import io.smallrye.jwt.auth.principal.JWTParser;
import io.smallrye.jwt.build.Jwt;
import java.io.IOException;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** The WebSocket parser must follow the identity provider's signing key rotation by itself. */
class JwtParserRotationTest {

  private static final String ISSUER = "https://issuer.example";

  @Test
  void acceptsTokensFromRotatedKeys() throws Exception {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(2048);
    KeyPair first = generator.generateKeyPair();
    KeyPair second = generator.generateKeyPair();
    AtomicReference<String> published = new AtomicReference<>(jwks("key-1", first));
    HttpServer server = serve(published);
    try {
      JWTParser parser =
          new JwtParserProducer(
                  ISSUER, "browser-service", "http://localhost:" + port(server) + "/jwks")
              .jwtParser();
      assertThat(parser.parse(token("key-1", first)).getSubject()).isEqualTo("alice");

      published.set(jwks("key-2", second));
      // jose4j ignores a refresh within 300 ms of the previous one.
      Thread.sleep(500);

      assertThat(parser.parse(token("key-2", second)).getSubject()).isEqualTo("alice");
    } finally {
      server.stop(0);
    }
  }

  private static int port(HttpServer server) {
    return server.getAddress().getPort();
  }

  private static HttpServer serve(AtomicReference<String> body) throws IOException {
    HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    server.createContext(
        "/jwks",
        exchange -> {
          byte[] bytes = body.get().getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, bytes.length);
          exchange.getResponseBody().write(bytes);
          exchange.close();
        });
    server.start();
    return server;
  }

  private static String token(String kid, KeyPair keys) {
    return Jwt.issuer(ISSUER)
        .audience("browser-service")
        .subject("alice")
        .jws()
        .keyId(kid)
        .sign(keys.getPrivate());
  }

  private static String jwks(String kid, KeyPair keys) {
    RSAPublicKey key = (RSAPublicKey) keys.getPublic();
    return "{\"keys\":[{\"kty\":\"RSA\",\"alg\":\"RS256\",\"use\":\"sig\",\"kid\":\""
        + kid
        + "\",\"n\":\""
        + base64(key.getModulus())
        + "\",\"e\":\""
        + base64(key.getPublicExponent())
        + "\"}]}";
  }

  private static String base64(BigInteger value) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray());
  }
}
