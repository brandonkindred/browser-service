package io.browserservice.api.error;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class ErrorCodeTest {

  @Test
  void wireCodesAreUnique() {
    assertThat(Arrays.stream(ErrorCode.values()).map(ErrorCode::getCode)).doesNotHaveDuplicates();
  }

  @Test
  void wireCodeIsTheConstantNameInLowerCase() {
    for (ErrorCode code : ErrorCode.values()) {
      assertThat(code.getCode()).isEqualTo(code.name().toLowerCase(java.util.Locale.ROOT));
    }
  }
}
