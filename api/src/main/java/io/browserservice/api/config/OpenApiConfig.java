package io.browserservice.api.config;

import com.looksee.browser.enums.Action;
import com.looksee.browser.enums.AlertChoice;
import com.looksee.browser.enums.MobileAction;
import io.quarkus.smallrye.openapi.OpenApiFilter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.eclipse.microprofile.openapi.OASFactory;
import org.eclipse.microprofile.openapi.OASFilter;
import org.eclipse.microprofile.openapi.models.Components;
import org.eclipse.microprofile.openapi.models.OpenAPI;
import org.eclipse.microprofile.openapi.models.Operation;
import org.eclipse.microprofile.openapi.models.PathItem;
import org.eclipse.microprofile.openapi.models.info.Info;
import org.eclipse.microprofile.openapi.models.media.Schema;
import org.eclipse.microprofile.openapi.models.security.SecurityRequirement;
import org.eclipse.microprofile.openapi.models.security.SecurityScheme;
import org.eclipse.microprofile.openapi.models.servers.Server;

/**
 * Completes the generated spec. Info and servers are set here because {@code @OpenAPIDefinition} is
 * only read from a JAX-RS {@code Application} class, which this service does not have. The
 * automatic OIDC security scheme is off ({@code quarkus.smallrye-openapi.auto-add-security}): it
 * embeds the issuer URL, so the spec would differ from run to run.
 */
@OpenApiFilter
public class OpenApiConfig implements OASFilter {

  /** Name of the {@code components.securitySchemes} entry referenced by /v1 operations. */
  public static final String BEARER_AUTH_SCHEME = "bearerAuth";

  /**
   * Declares a single {@code bearerAuth} OIDC JWT security scheme and requires it on every
   * operation under {@code /v1/}. Endpoints outside that prefix (e.g. {@code /healthz}, {@code
   * /readyz}, {@code /metrics}) remain unauthenticated and therefore carry no security requirement.
   */
  @Override
  public void filterOpenAPI(OpenAPI openApi) {
    openApi.setInfo(info());
    openApi.setServers(
        List.of(
            server("http://browser-service.internal", "Internal VPC endpoint"),
            server("http://localhost:8080", "Local development")));

    Components components = openApi.getComponents();
    if (components == null) {
      components = OASFactory.createComponents();
      openApi.setComponents(components);
    }
    // SmallRye returns Collections.unmodifiableMap() from getSecuritySchemes() when the model
    // already has any entries — copy into a fresh map before mutating to avoid UOE at startup.
    Map<String, SecurityScheme> existing = components.getSecuritySchemes();
    Map<String, SecurityScheme> schemes =
        existing == null ? new HashMap<>() : new HashMap<>(existing);
    schemes.put(BEARER_AUTH_SCHEME, bearerJwtScheme());
    components.setSecuritySchemes(schemes);

    // These deserialize from their short names, but the generator lists the Java constant names.
    useWireNames(components, Action.class, Action::getShortName);
    useWireNames(components, AlertChoice.class, AlertChoice::toString);
    useWireNames(components, MobileAction.class, MobileAction::getShortName);

    if (openApi.getPaths() == null || openApi.getPaths().getPathItems() == null) {
      return;
    }
    openApi
        .getPaths()
        .getPathItems()
        .forEach(
            (path, pathItem) -> {
              if (path == null || !path.startsWith("/v1/")) {
                return;
              }
              for (Operation op : operationsOf(pathItem)) {
                if (op == null) {
                  continue;
                }
                requireBearerAuth(op);
                requireBody(op);
                CommonErrorResponses.add(path, op);
              }
            });
  }

  private static <E extends Enum<E>> void useWireNames(
      Components components, Class<E> type, Function<E, String> wireName) {
    Map<String, Schema> schemas = components.getSchemas();
    Schema schema = schemas == null ? null : schemas.get(type.getSimpleName());
    if (schema != null) {
      schema.setEnumeration(
          Arrays.stream(type.getEnumConstants())
              .<Object>map(wireName)
              .collect(Collectors.toList()));
    }
  }

  /**
   * Marks the body of a {@code /v1/} operation as required, which the generator leaves out. No
   * {@code /v1/} operation works without its body.
   */
  private static void requireBody(Operation op) {
    if (op.getRequestBody() != null) {
      op.getRequestBody().setRequired(true);
    }
  }

  private static Info info() {
    return OASFactory.createInfo()
        .title("Browser Service")
        .version("v1")
        .description(
            "Standalone service that exposes Selenium/Appium browser sessions over HTTP. "
                + "Remote browser sessions for programmatic web interaction.")
        .license(OASFactory.createLicense().name("MIT").url("https://opensource.org/licenses/MIT"));
  }

  private static Server server(String url, String description) {
    return OASFactory.createServer().url(url).description(description);
  }

  private static SecurityScheme bearerJwtScheme() {
    return OASFactory.createSecurityScheme()
        .type(SecurityScheme.Type.HTTP)
        .scheme("bearer")
        .bearerFormat("JWT")
        .description("OIDC-signed JWT bearer token. Required on every /v1/ request.");
  }

  private static void requireBearerAuth(Operation op) {
    List<SecurityRequirement> existing = op.getSecurity();
    List<SecurityRequirement> security = existing == null ? new ArrayList<>() : existing;
    boolean alreadyRequired =
        security.stream().anyMatch(req -> req.getScheme(BEARER_AUTH_SCHEME) != null);
    if (!alreadyRequired) {
      security.add(OASFactory.createSecurityRequirement().addScheme(BEARER_AUTH_SCHEME));
    }
    op.setSecurity(security);
  }

  private static Operation[] operationsOf(PathItem item) {
    return new Operation[] {
      item.getGET(),
      item.getPUT(),
      item.getPOST(),
      item.getDELETE(),
      item.getOPTIONS(),
      item.getHEAD(),
      item.getPATCH(),
      item.getTRACE()
    };
  }
}
