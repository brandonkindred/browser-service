package io.browserservice.api.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.browserservice.api.error.ValidationFailedException;
import jakarta.validation.Valid;
import jakarta.validation.Validation;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RequestValidatorTest {

  record Item(@NotBlank String label) {}

  record Outer(@Valid Item item, @Valid List<Item> items) {}

  private final RequestValidator validator =
      new RequestValidator(
          Validation.buildDefaultValidatorFactory().getValidator(), new ObjectMapper());

  @Test
  void nestedFieldsAreNamedByTheirFullPath() {
    Outer invalid = new Outer(new Item(""), List.of(new Item("")));

    ValidationFailedException failure =
        catchThrowableOfType(ValidationFailedException.class, () -> validator.validate(invalid));

    assertThat(failure.getCode()).isEqualTo("validation_failed");
    assertThat((Map<?, ?>) failure.getDetails().get("fields"))
        .extracting(Map::keySet)
        .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.ITERABLE)
        .containsExactlyInAnyOrder("item.label", "items[0].label");
  }
}
