package io.browserservice.api.config;

import io.quarkus.arc.Unremovable;
import io.quarkus.credentials.CredentialsProvider;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Named;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Database credentials that can change while the service runs. The pool asks for them for every new
 * connection, so reading the password file each time picks up a rotated password without a restart
 * (RB-012). Without a file it returns the configured password.
 */
@ApplicationScoped
@Named("secret-file")
@Unremovable
public class DatabaseCredentials implements CredentialsProvider {

  private final String username;
  private final Optional<String> password;
  private final Optional<String> passwordFile;

  /** Reads where the credentials come from. */
  public DatabaseCredentials(
      @ConfigProperty(name = "quarkus.datasource.username") String username,
      @ConfigProperty(name = "quarkus.datasource.password") Optional<String> password,
      @ConfigProperty(name = "browserservice.database.password-file")
          Optional<String> passwordFile) {
    this.username = username;
    this.password = password;
    this.passwordFile = passwordFile.filter(path -> !path.isBlank());
  }

  @Override
  public Map<String, String> getCredentials(String providerName) {
    return Map.of(
        USER_PROPERTY_NAME,
        username,
        PASSWORD_PROPERTY_NAME,
        passwordFile.map(DatabaseCredentials::read).orElseGet(() -> password.orElse("")));
  }

  private static String read(String path) {
    try {
      // The secret is the whole file; the generated password has no surrounding whitespace.
      return Files.readString(Path.of(path)).strip();
    } catch (IOException e) {
      throw new UncheckedIOException("cannot read the database password file", e);
    }
  }
}
