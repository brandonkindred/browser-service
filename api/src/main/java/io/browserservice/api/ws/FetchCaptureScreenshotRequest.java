package io.browserservice.api.ws;

import java.util.UUID;

/** Params of {@code capture.fetchScreenshot}. */
public record FetchCaptureScreenshotRequest(UUID captureId) {}
