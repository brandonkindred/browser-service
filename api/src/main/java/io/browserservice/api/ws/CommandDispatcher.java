package io.browserservice.api.ws;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;
import io.browserservice.api.error.UnknownOpException;
import io.browserservice.api.validation.RequestValidator;
import io.browserservice.api.ws.CommandDescriptor.NoParams;
import jakarta.inject.Singleton;

/**
 * Runs WS command frames, each from its {@link CommandDescriptor}. Params are read through the
 * {@link RequestValidator} shared with REST.
 */
@Singleton
public class CommandDispatcher {

  private final RequestValidator requestValidator;
  private final CommandCatalog catalog;

  public CommandDispatcher(RequestValidator requestValidator, CommandCatalog catalog) {
    this.requestValidator = requestValidator;
    this.catalog = catalog;
  }

  public DispatchResult dispatch(WsConnectionState conn, String op, JsonNode params) {
    JsonNode input = params == null ? NullNode.getInstance() : params;
    Object result = run(descriptor(op), conn, input);
    return result instanceof DispatchResult dr ? dr : new DispatchResult.Json(result);
  }

  private CommandDescriptor<?> descriptor(String op) {
    CommandDescriptor<?> descriptor = catalog.descriptors().get(op);
    if (descriptor == null) {
      throw new UnknownOpException(op);
    }
    return descriptor;
  }

  private <R> Object run(CommandDescriptor<R> descriptor, WsConnectionState conn, JsonNode params) {
    if (!descriptor.paramsFirst()) {
      descriptor.checkBinding(conn);
    }
    // Operations without params ignore whatever the frame carries.
    R request =
        descriptor.requestType() == NoParams.class
            ? descriptor.requestType().cast(new NoParams())
            : requestValidator.parse(params, descriptor.requestType());
    return descriptor.handler().handle(conn, request);
  }
}
