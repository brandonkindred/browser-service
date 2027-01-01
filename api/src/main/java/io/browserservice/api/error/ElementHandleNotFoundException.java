package io.browserservice.api.error;

import java.util.Map;

public class ElementHandleNotFoundException extends ApiException {
  public ElementHandleNotFoundException(String handle) {
    super(
        ErrorCode.ELEMENT_HANDLE_NOT_FOUND,
        "element handle not found: " + handle,
        Map.of("element_handle", handle));
  }
}
