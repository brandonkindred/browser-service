package io.browserservice.api.service;

import com.looksee.browser.DriverOps;
import com.looksee.browser.ScreenshotPng;
import io.browserservice.api.audit.AuditType;
import io.browserservice.api.audit.Audited;
import io.browserservice.api.dto.CaptureRequest;
import io.browserservice.api.dto.CaptureResponse;
import io.browserservice.api.dto.CaptureScreenshotRef;
import io.browserservice.api.dto.CapturedElement;
import io.browserservice.api.dto.PngEncoding;
import io.browserservice.api.dto.ScreenshotStrategy;
import io.browserservice.api.error.UpstreamUnavailableException;
import io.browserservice.api.persistence.BrowserSessionTracker;
import io.browserservice.api.security.NavigationPolicy;
import io.browserservice.api.session.CallerId;
import io.browserservice.api.session.CaptureStore;
import io.browserservice.api.session.DriverBinding;
import io.browserservice.api.session.SessionEnded;
import io.browserservice.api.session.SessionHandle;
import io.browserservice.api.session.SessionLauncher;
import io.browserservice.api.session.SessionLifecycle;
import io.browserservice.api.session.SessionStore;
import jakarta.inject.Singleton;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.openqa.selenium.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Singleton
public class CaptureService {

  private static final Logger log = LoggerFactory.getLogger(CaptureService.class);

  private final SessionLauncher launcher;
  private final SessionLifecycle lifecycle;
  private final SessionStore store;
  private final CaptureStore captures;
  private final NavigationPolicy navigationPolicy;
  private final ScreenshotRenderer renderer;
  private final SessionExecutor executor;
  private final BrowserSessionTracker tracker;

  public CaptureService(
      SessionLauncher launcher,
      SessionLifecycle lifecycle,
      SessionStore store,
      CaptureStore captures,
      NavigationPolicy navigationPolicy,
      ScreenshotRenderer renderer,
      SessionExecutor executor,
      BrowserSessionTracker tracker) {
    this.launcher = launcher;
    this.lifecycle = lifecycle;
    this.store = store;
    this.captures = captures;
    this.navigationPolicy = navigationPolicy;
    this.renderer = renderer;
    this.executor = executor;
    this.tracker = tracker;
  }

  @Audited(
      value = {AuditType.NAVIGATE, AuditType.SCREENSHOT},
      action = "capture")
  public CaptureResponse capture(CaptureRequest req, CallerId caller) {
    navigationPolicy.check(caller, req.url());
    ScreenshotStrategy strategy =
        req.strategy() == null ? ScreenshotStrategy.VIEWPORT : req.strategy();
    PngEncoding encoding = req.encoding() == null ? PngEncoding.BINARY : req.encoding();
    boolean includeSource = Boolean.TRUE.equals(req.includeSource());
    String xpath = req.xpath();

    SessionHandle handle =
        launcher.launch(caller, req.browserType(), null, tracker::recordCapture).handle();
    try {
      // Launching stays outside the executor, as in SessionService. A rejection here still
      // reaches the finally block, which closes the session and frees its permit.
      return executor.run(
          handle.id(),
          caller,
          SessionExecutor.Policy.CAPTURE,
          sess -> {
            try {
              DriverBinding binding = sess.binding();
              DriverOps ops = binding.ops();
              try {
                ops.navigateTo(req.url());
              } catch (TimeoutException e) {
                // The browser did visit the URL, so a slow page is still audited.
                store.setAuditUrl(sess.id(), req.url());
                throw e;
              }
              store.setAuditUrl(sess.id(), req.url());
              ops.waitForPageToLoad();

              CapturedElement element = readElement(ops, xpath);

              ScreenshotPng shot = renderer.render(binding, strategy);
              byte[] pngBytes = shot.png();
              // An inline capture already has its bytes, so it gets an id but takes no memory.
              UUID captureId =
                  encoding == PngEncoding.BASE64
                      ? UUID.randomUUID()
                      : captures.put(caller, pngBytes, shot.width(), shot.height());
              CaptureScreenshotRef ref =
                  buildRef(captureId, pngBytes, shot.width(), shot.height(), encoding);

              String source = null;
              if (includeSource) {
                source = ops.getSource();
              }

              String currentUrl = binding.driver().getCurrentUrl();
              return new CaptureResponse(captureId, currentUrl, ref, source, element);
            } catch (RuntimeException e) {
              throw e;
            } catch (Exception e) {
              throw new UpstreamUnavailableException("capture failed: " + e.getMessage(), e);
            }
          });
    } finally {
      try {
        lifecycle.close(handle.id(), SessionEnded.Reason.CAPTURE_FINISHED);
      } catch (Exception e) {
        log.warn("failed to clean up capture session {}: {}", handle.id(), e.toString());
      }
      // Does nothing if the close above quit the browser; frees it if not.
      handle.closeOnce();
    }
  }

  private static CapturedElement readElement(DriverOps ops, String xpath) {
    if (xpath == null || xpath.isBlank()) {
      return null;
    }
    return ElementReader.read(ops, xpath)
        .map(r -> new CapturedElement(true, r.displayed(), r.attributes(), r.rect()))
        .orElseGet(() -> new CapturedElement(false, false, Map.of(), null));
  }

  private static CaptureScreenshotRef buildRef(
      UUID captureId, byte[] pngBytes, int width, int height, PngEncoding encoding) {
    if (encoding == PngEncoding.BASE64) {
      return new CaptureScreenshotRef(
          Base64.getEncoder().encodeToString(pngBytes), null, width, height);
    }
    return new CaptureScreenshotRef(
        null, "/v1/capture/" + captureId + "/screenshot", width, height);
  }

  /**
   * Fetches a deferred capture screenshot. Only the caller who made the capture can fetch it;
   * anyone else gets the same error as for an unknown id.
   */
  public CaptureStore.CaptureEntry fetchScreenshot(UUID captureId, CallerId caller) {
    return captures.get(captureId, caller);
  }
}
