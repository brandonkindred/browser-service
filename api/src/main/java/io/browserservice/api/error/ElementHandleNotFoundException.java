package io.browserservice.api.error;

import jakarta.ws.rs.core.Response;
import java.util.Map;

public class ElementHandleNotFoundException extends ApiException {
  public ElementHandleNotFoundException(String handle) {
    super(
        "element_handle_not_found",
        Response.Status.NOT_FOUND,
        "element handle not found: " + handle,
        Map.of("element_handle", handle));
  }
}
