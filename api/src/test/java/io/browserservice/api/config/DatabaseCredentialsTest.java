package io.browserservice.api.config;

import static io.quarkus.credentials.CredentialsProvider.PASSWORD_PROPERTY_NAME;
import static io.quarkus.credentials.CredentialsProvider.USER_PROPERTY_NAME;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DatabaseCredentialsTest {

  @Test
  void rereadsThePasswordFileEveryTime(@TempDir Path dir) throws IOException {
    Path file = Files.writeString(dir.resolve("password"), "first\n");
    DatabaseCredentials credentials =
        new DatabaseCredentials("app", Optional.of("unused"), Optional.of(file.toString()));

    assertThat(credentials.getCredentials("x"))
        .containsEntry(USER_PROPERTY_NAME, "app")
        .containsEntry(PASSWORD_PROPERTY_NAME, "first");

    Files.writeString(file, "rotated");

    assertThat(credentials.getCredentials("x")).containsEntry(PASSWORD_PROPERTY_NAME, "rotated");
  }

  @Test
  void fallsBackToTheConfiguredPassword() {
    DatabaseCredentials credentials =
        new DatabaseCredentials("app", Optional.of("configured"), Optional.of(""));

    assertThat(credentials.getCredentials("x")).containsEntry(PASSWORD_PROPERTY_NAME, "configured");
  }
}
