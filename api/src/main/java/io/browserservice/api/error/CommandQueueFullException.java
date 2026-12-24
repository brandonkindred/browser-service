package io.browserservice.api.error;

import jakarta.ws.rs.core.Response;
import java.util.Map;

public class CommandQueueFullException extends ApiException {
  public CommandQueueFullException(int depth) {
    super(
        "command_queue_full",
        Response.Status.SERVICE_UNAVAILABLE,
        "command queue is full; wait for in-flight responses before sending more",
        Map.of("queueDepth", depth));
  }
}
