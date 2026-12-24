package io.browserservice.api.openapi;

import static io.browserservice.api.openapi.OpenApiDocuments.asMap;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.looksee.browser.enums.Action;
import com.looksee.browser.enums.AlertChoice;
import com.looksee.browser.enums.BrowserType;
import com.looksee.browser.enums.MobileAction;
import io.browserservice.api.dto.DomRemovePreset;
import io.browserservice.api.dto.MouseMoveMode;
import io.browserservice.api.dto.NavigateStatus;
import io.browserservice.api.dto.PngEncoding;
import io.browserservice.api.dto.ScreenshotStrategy;
import io.browserservice.api.dto.ScrollMode;
import io.browserservice.api.web.JwtAuthIT;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Every enum value the spec advertises must be one the running service understands. */
@QuarkusTest
@QuarkusTestResource(OidcWiremockTestResource.class)
@TestProfile(JwtAuthIT.AuthTestProfile.class)
class EnumWireValuesTest {

  /** Component schema name to the Java type it describes. */
  private static final Map<String, Class<? extends Enum<?>>> ENUMS =
      Map.of(
          "Action", Action.class,
          "AlertChoice", AlertChoice.class,
          "BrowserType", BrowserType.class,
          "DomRemovePreset", DomRemovePreset.class,
          "MobileAction", MobileAction.class,
          "MouseMoveMode", MouseMoveMode.class,
          "NavigateStatus", NavigateStatus.class,
          "PngEncoding", PngEncoding.class,
          "ScreenshotStrategy", ScreenshotStrategy.class,
          "ScrollMode", ScrollMode.class);

  /** Enums that appear in responses. */
  private static final List<String> SENT = List.of("BrowserType", "NavigateStatus");

  @Inject ObjectMapper mapper;

  @Test
  void everyAdvertisedValueDeserializes() throws JsonProcessingException {
    Map<String, Object> schemas = schemas();
    List<String> checked = new ArrayList<>();
    for (Map.Entry<String, Object> entry : schemas.entrySet()) {
      Map<String, Object> schema = asMap(entry.getValue());
      if (schema.containsKey("enum")) {
        assertDeserializes(entry.getKey(), schema.get("enum"));
        checked.add(entry.getKey());
      }
      for (Object property : asMap(schema.get("properties")).values()) {
        // An enum listed on a property narrows the component that the property refers to. One with
        // no reference is a String field, such as the probes' status.
        if (asMap(property).containsKey("enum") && asMap(property).containsKey("allOf")) {
          assertDeserializes(referencedSchema(asMap(property)), asMap(property).get("enum"));
        }
      }
    }
    assertThat(checked).containsExactlyInAnyOrderElementsOf(ENUMS.keySet());
  }

  @Test
  void everySentValueIsAdvertised() throws JsonProcessingException {
    Map<String, Object> schemas = schemas();
    for (String name : SENT) {
      List<?> advertised = (List<?>) asMap(schemas.get(name)).get("enum");
      for (Enum<?> constant : ENUMS.get(name).getEnumConstants()) {
        String sent = mapper.readValue(mapper.writeValueAsString(constant), String.class);
        assertThat(advertised.contains(sent)).as("%s sends %s", name, sent).isTrue();
      }
    }
  }

  private static Map<String, Object> schemas() {
    return asMap(asMap(OpenApiDocuments.served().get("components")).get("schemas"));
  }

  private static String referencedSchema(Map<String, Object> property) {
    Object ref = asMap(((List<?>) property.get("allOf")).get(0)).get("$ref");
    return String.valueOf(ref).replace("#/components/schemas/", "");
  }

  private void assertDeserializes(String name, Object values) throws JsonProcessingException {
    assertThat(ENUMS).containsKey(name);
    for (Object value : (List<?>) values) {
      Object parsed = mapper.readValue(mapper.writeValueAsString(value), ENUMS.get(name));
      assertThat(parsed).as("%s accepts %s", name, value).isNotNull();
    }
  }
}
