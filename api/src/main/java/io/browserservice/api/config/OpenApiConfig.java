package io.browserservice.api.config;

import io.quarkus.smallrye.openapi.OpenApiFilter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.microprofile.openapi.OASFactory;
import org.eclipse.microprofile.openapi.OASFilter;
import org.eclipse.microprofile.openapi.models.Components;
import org.eclipse.microprofile.openapi.models.OpenAPI;
import org.eclipse.microprofile.openapi.models.Operation;
import org.eclipse.microprofile.openapi.models.PathItem;
import org.eclipse.microprofile.openapi.models.security.SecurityRequirement;
import org.eclipse.microprofile.openapi.models.security.SecurityScheme;

/**
 * Adds the security scheme to the generated spec. Title, license and servers come from {@code
 * quarkus.smallrye-openapi.*} in {@code application.yaml}, which also turns off the automatic OIDC
 * scheme: it would repeat this one and embed the deployment's issuer URL. Server URLs have no
 * {@code /v1} suffix because the generated paths already carry it.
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
              }
            });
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
