package io.browserservice.api.error;

import static org.assertj.core.api.Assertions.assertThat;

import com.looksee.browser.MissingInputException;
import com.looksee.browser.enums.Action;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class ErrorMapperMissingInputTest {

  @Test
  void missingActionInputMapsTo400() {
    ErrorMapper.Mapped mapped =
        ErrorMapper.map(new MissingInputException(Action.SEND_KEYS), "req-1");

    assertThat(mapped.status()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(mapped.body().code()).isEqualTo("validation_failed");
    assertThat(mapped.body().message()).startsWith("input ");
  }

  @Test
  void otherIllegalArgumentsStayServerErrors() {
    ErrorMapper.Mapped mapped = ErrorMapper.map(new IllegalArgumentException("bug"), "req-2");

    assertThat(mapped.status()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
  }
}
