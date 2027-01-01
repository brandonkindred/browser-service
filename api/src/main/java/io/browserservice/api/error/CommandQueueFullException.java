package io.browserservice.api.error;

import java.util.Map;

public class CommandQueueFullException extends ApiException {
  public CommandQueueFullException(int depth) {
    super(
        ErrorCode.COMMAND_QUEUE_FULL,
        "command queue is full; wait for in-flight responses before sending more",
        Map.of("queueDepth", depth));
  }
}
