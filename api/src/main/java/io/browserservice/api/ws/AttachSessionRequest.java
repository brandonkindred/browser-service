package io.browserservice.api.ws;

import java.util.UUID;

/** Params of {@code session.attach}. */
public record AttachSessionRequest(UUID sessionId) {}
